import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.stream.*;

/** Compile alongside tools/Build.java, using the same official server mappings. */
public final class BridgeBuild {
    private static final Path DIR = Path.of("plugin-bridge");
    private static final Path OUTPUT = DIR.resolve("build").toAbsolutePath();
    private static final String RELEASE = "1.20.1-0.1.5";
    private static final String RUNTIME = "soil-runtime-" + RELEASE + ".jar";
    private static final String MOD = "soil-plugins-" + RELEASE + ".jar";
    private static final Path CACHE = DIR.resolve("downloads");
    private static final ArrayList<Path> libs = new ArrayList<>(), spigot = new ArrayList<>();
    private static List<Install.Entry> deps;
    private static Path classes(String name) { return Build.BUILD.resolve("soil-" + name); }
    private static void dependencies() throws Exception {
        deps=Install.dependencies(Files.newInputStream(DIR.resolve("dependencies.lock")),true);
        for (Install.Entry entry:deps) {
            var file = Install.resolve(entry,CACHE,null).toAbsolutePath();
            if (entry.name().startsWith("worldedit-bukkit-")) continue;
            if (!entry.name().startsWith("spigot-api-")) libs.add(file);
            if (!entry.name().startsWith("paper-api-")) spigot.add(file);
        }
        for (Path p : Build.classpath()) {
            String name=p.getFileName().toString();
            if (name.matches("(guava|gson|failureaccess|fastutil|joml|slf4j-api|log4j-api|asm|asm-commons|commons-lang3)-[0-9].*\\.jar")) {
                libs.add(p);
                spigot.add(p);
            }
        }
    }
    private static void fixtures() throws Exception {
        for (String kind : List.of("bukkit","spigot","paper","broken","consumer","duplicate","bootstrap","missing","newer","interop")) {
            Path root=DIR.resolve("test").resolve(kind);
            if (!Files.isDirectory(root)) continue;
            var sources=Build.files(root,".java");
            Path dest=classes("fixture-"+kind);
            if (sources.isEmpty()) Build.clear(dest);
            else Build.compile(sources,dest,Set.of("paper","bootstrap").contains(kind) ? libs : spigot);
            for (var file : Build.files(root,".yml")) Files.copy(file,dest.resolve(root.relativize(file)));
            Build.jar(OUTPUT.resolve("test-"+kind+".jar"),dest);
        }
        System.out.println("Built test plugins using the official 1.20.1 APIs");
    }
    /**
     * A JDK Server proxy eagerly initializes every method parameter type, which in turn
     * queries Bukkit's registries before Bukkit.setServer is possible. Emit direct
     * implementations of abstract methods against the locked API instead. A method
     * lookup never initializes the classes in the signature. Inherit real defaults.
     */
    private static Path adapter(List<Path> cp,boolean player) throws Exception {
        String iface=player ? "org.bukkit.entity.Player" : "org.bukkit.Server";
        String className=player ? "PlayerAdapter" : "ServerAdapter";
        String parent=player ? " extends org.bukkit.craftbukkit.entity.CraftHumanEntity" : "";
        var urls=new ArrayList<java.net.URL>();
        for(var p:cp) urls.add(p.toUri().toURL());
        var folder=classes("generated");
        if (!player) Build.clear(folder);
        var output=folder.resolve(className+".java");
        try (var loader=new java.net.URLClassLoader(urls.toArray(java.net.URL[]::new),ClassLoader.getPlatformClassLoader())) {
            var type=Class.forName(iface,false,loader);
            var methods=new TreeMap<String,java.lang.reflect.Method>();
            for (var m:type.getMethods()) {
                boolean intercept=player && m.isDefault() &&
                        Set.of("sendMessage","sendActionBar","teleportAsync").contains(m.getName());
                if (!java.lang.reflect.Modifier.isAbstract(m.getModifiers()) && !intercept) continue;
                String key=m.getName()+Arrays.toString(m.getParameterTypes());
                methods.merge(key,m,(a,b)->a.getReturnType().isAssignableFrom(b.getReturnType()) ? b : a);
            }
            var source=new StringBuilder("""
                    package %s;
                    @SuppressWarnings({"unchecked","deprecation","removal"})
                    public final class %s%s implements %s {
                        private final java.lang.reflect.InvocationHandler delegate;
                        public %s(java.lang.reflect.InvocationHandler delegate) { this.delegate=delegate; }
                        private static java.lang.reflect.Method lookup(String name, Class<?>... args) {
                            try { return %s.class.getMethod(name,args); }
                            catch(ReflectiveOperationException e) { throw new ExceptionInInitializerError(e); }
                        }
                        private Object call(java.lang.reflect.Method method,Object[] args) {
                            try { return delegate.invoke(this,method,args); }
                            catch (RuntimeException|Error e) { throw e; }
                            catch (Throwable e) { throw new java.lang.reflect.UndeclaredThrowableException(e); }
                        }
                    """.formatted(player ? "dev.soil.runtime" : "dev.soil.runtime.v1_20_R1",className,parent,iface,className,iface));
            int index=0;
            for (var method:methods.values()) {
                var signature=new StringJoiner(",");
                var types=new StringBuilder();
                var args=new StringJoiner(",");
                int i=0;
                for(var t:method.getParameterTypes()) {
                    String n=t.getCanonicalName();
                    signature.add(n+" a"+i);
                    args.add("a"+i++);
                    types.append(",").append(n).append(".class");
                }
                String result=method.getReturnType().getCanonicalName(),name=method.getName(),id="M"+index++;
                source.append("private static final java.lang.reflect.Method "+id+"=lookup(\""+name+"\""+types+");\n");
                source.append("public "+result+" "+name+"("+signature+") { ");
                if (!result.equals("void")) source.append("return ("+result+")");
                source.append("call("+id+",new Object[]{"+args+"}); }\n");
            }
            Files.writeString(output,source.append("}\n"));
        }
        return output;
    }
    // The adapter lives in WorldEdit's loader only. Never expose its classes or the third-party
    // plugin JAR on the global/runtime classpath.
    private static void worldEditAdapter(Path runtime,List<Path> cp) throws Exception {
        var we=deps.stream().filter(d->d.name().startsWith("worldedit-bukkit-")).findFirst().orElseThrow();
        var api=new ArrayList<>(cp);
        api.add(runtime);
        api.add(CACHE.resolve(we.name()).toAbsolutePath());
        var compiled=classes("worldedit-adapter");
        Build.compile(Build.files(DIR.resolve("adapters/worldedit"),".java"),compiled,api);
        var archive=runtime.resolve("META-INF/soil-adapters/worldedit");
        Files.createDirectories(archive);
        Files.writeString(archive.resolve("plugin.sha256"),we.sha());
        for (var source:Build.files(compiled,".class")) {
            var dest=archive.resolve(compiled.relativize(source));
            Files.createDirectories(dest.getParent());
            Files.copy(source,dest);
        }
    }
    /** Only the member names used by the audited 1.20.1 reflection paths.
     * Derive their SRG targets from the same local Forge installation as the mod. */
    private static void cmiAdapter(Path runtime,List<Path> api) throws Exception {
        var dir=runtime.resolve("META-INF/soil-adapters/cmilib");
        Files.createDirectories(dir);
        var merged=Build.libs.resolve("de/oceanlabs/mcp/mcp_config/"+Build.MCP+"/mcp_config-"+Build.MCP+"-mappings-merged.txt");
        var types=Set.of("server.network.ServerGamePacketListenerImpl","server.MinecraftServer","server.ServerAdvancementManager",
                "server.level.ServerPlayer","nbt.CompoundTag","nbt.ListTag","nbt.StringTag","nbt.Tag","nbt.TagParser",
                "network.chat.Component$Serializer","world.item.ItemStack","world.item.Item","locale.Language",
                "world.entity.Entity","world.entity.LivingEntity","server.level.ServerLevel","world.level.Level",
                "resources.ResourceLocation","network.chat.Component","world.inventory.AbstractContainerMenu");
        var entries=new TreeSet<String>();
        String owner=null;
        try (var lines=Files.newBufferedReader(merged)) {
            String line;
            while ((line=lines.readLine())!=null) {
                if (line.isEmpty() || line.startsWith("tsrg2 ")) continue;
                if (!line.startsWith("\t")) {
                    String name=line.substring(line.indexOf(' ')+1).replace('/','.');
                    owner=name.startsWith("net.minecraft.") && types.contains(name.substring("net.minecraft.".length())) ? name : null;
                } else if (owner!=null && !line.startsWith("\t\t")) {
                    var fields=line.trim().split(" ");
                    String key=fields[0],target=fields[fields.length-1];
                    if (key.matches("[a-zA-Z_]{1,3}") && target.matches("[mf]_[0-9]+_")) entries.add(owner+" "+key+" "+target);
                }
            }
        }
        if (!entries.contains("net.minecraft.server.MinecraftServer az m_129889_") ||
                !entries.contains("net.minecraft.server.level.ServerPlayer c f_8906_"))
            throw new IOException("Unsupported CMILib member map");
        Files.writeString(dir.resolve("members.txt"),String.join("\n",entries)+"\n");
        var classes=classes("cmilib");
        var cp=Build.classpath();
        cp.addAll(api);
        cp.add(runtime);
        Build.compile(Build.files(DIR.resolve("adapters/cmilib"),".java"),classes,cp);
        var input=Build.BUILD.resolve("soil-cmilib-dev.jar");
        var output=Build.BUILD.resolve("soil-cmilib.jar");
        Build.jar(input,classes);
        Build.tool("soil-cmilib-remap","-jar",Build.renamer.toString(),"--input",input.toString(),"--output",
                output.toString(),"--names",Build.MAP.toString(),"--reverse","--lib",Build.GAME.toString(),
                "--lib",Build.universal.toString(),"--threads","2");
        String binding="dev/soil/runtime/CmiNative.class";
        try (var jar=new JarFile(output.toFile());var in=jar.getInputStream(jar.getJarEntry(binding))) {
            Files.copy(in,runtime.resolve(binding));
        }
    }
    private static void runtime() throws Exception {
        var contract=classes("contract");
        var cp = new ArrayList<>(libs);
        cp.add(contract);
        var runtime=classes("runtime");
        var sources=new ArrayList<>(Build.files(DIR.resolve("runtime"),".java"));
        sources.add(adapter(cp,false));
        sources.add(adapter(cp,true));
        Build.compile(sources,runtime,cp);
        worldEditAdapter(runtime,cp);
        cmiAdapter(runtime,cp);
        var resources=DIR.resolve("runtime-resources");
        if (Files.isDirectory(resources)) Build.jar(OUTPUT.resolve(RUNTIME),resources,runtime);
        else Build.jar(OUTPUT.resolve(RUNTIME),runtime);
        if (Files.isDirectory(DIR.resolve("test-driver"))) {
            var driver=classes("test-driver");
            cp.add(runtime);
            // Only the isolated JVM tests need a logging provider. Forge supplies its
            // own Log4j implementation when launching a real server.
            for (var path:Build.classpath()) if (path.getFileName().toString().startsWith("log4j-core-")) cp.add(path);
            if (Files.isDirectory(resources)) cp.add(resources.toAbsolutePath());
            Build.compile(Build.files(DIR.resolve("test-driver"),".java"),driver,cp);
            cp.add(driver);
            Files.writeString(OUTPUT.resolve("test-classpath.txt"),Build.cp(cp));
            for (String name:List.of("BridgeTest","ScheduleTest","LifecycleTest","InterconnectTest","TranslationTest","ChunkRequestsTest",
                    "EventRegistrationTest","InteractionTest")) {
                if (!Files.exists(driver.resolve("dev/soil/runtime/" + name + ".class"))) continue;
                Build.tool("soil-"+name,"-ea","-Dfile.encoding=UTF-8","-Duser.language=en","-cp",Build.cp(cp),"dev.soil.runtime."+name,OUTPUT.toString());
                System.out.print(Files.readString(Build.BUILD.resolve("soil-"+name+".log")));
            }
        }
    }
    private static void forge() throws Exception {
        var witness=classes("mod-witness");
        var witnessCp=Build.classpath();
        witnessCp.add(classes("api"));
        Build.compile(Build.files(DIR.resolve("test-mod/src"),".java"),witness,witnessCp);
        var rawWitness=OUTPUT.resolve("test-mod-dev.jar");
        Build.jar(rawWitness,DIR.resolve("test-mod/resources"),witness);
        Build.tool("soil-witness-remap","-jar",Build.renamer.toString(),"--input",rawWitness.toString(),"--output",
            OUTPUT.resolve("test-soilcheck.jar").toString(),"--names",Build.MAP.toString(),"--reverse",
            "--lib",Build.GAME.toString(),"--lib",Build.universal.toString(),"--threads","2");
        var shared=classes("contract");
        var cp=Build.classpath();
        cp.add(shared);
        var forge=classes("forge");
        Build.compile(Build.files(DIR.resolve("forge/src"),".java"),forge,cp);
        var lines=new ArrayList<String>();
        for (var entry:Install.dependencies(Files.newInputStream(DIR.resolve("dependencies.lock")),false))
            lines.add(entry.sha()+" "+entry.name());
        lines.add(Install.sha(OUTPUT.resolve(RUNTIME))+" "+RUNTIME);
        Files.writeString(forge.resolve("soil-classpath.sha256"),String.join("\n",lines)+"\n");
        var dev=OUTPUT.resolve("soil-plugins-dev.jar");
        Build.jar(dev,DIR.resolve("forge/resources"),shared,forge);
        var output=OUTPUT.resolve(MOD);
        Build.tool("soil-remap","-jar",Build.renamer.toString(),"--input",dev.toString(),"--output",output.toString(),
            "--names",Build.MAP.toString(),"--reverse","--lib",Build.GAME.toString(),"--lib",Build.universal.toString(),"--threads","2");
        try (var jar=new JarFile(output.toFile())) {
            if (jar.getEntry("META-INF/mods.toml")==null || jar.getEntry("soil-classpath.sha256")==null ||
                jar.stream().anyMatch(e->e.getName().startsWith("org/bukkit/") || e.getName().startsWith("net/minecraft/")))
                throw new IOException("Invalid mod");
        }
    }
    // This opt-in fixture needs a local core development build. It is never a
    // dependency of the installer, the bridge mod, or the public API.
    private static void regionalTest() throws Exception {
        var core=Build.BUILD.resolve(Build.RELEASE+"-dev.jar");
        if (!Files.isRegularFile(core)) {
            Files.deleteIfExists(OUTPUT.resolve("test-region-roundtrip.jar"));
            System.out.println("No "+Build.RELEASE+" dev JAR. Skipping the optional region round-trip fixture.");
            return;
        }
        var compiled=classes("region-roundtrip");
        var cp=Build.classpath();
        cp.add(core);
        cp.add(classes("api"));
        Build.compile(Build.files(DIR.resolve("test-region/src"),".java"),compiled,cp);
        var named=OUTPUT.resolve("test-region-dev.jar");
        Build.jar(named,DIR.resolve("test-region/resources"),compiled);
        Build.tool("soil-region-remap","-jar",Build.renamer.toString(),"--input",named.toString(),"--output",
                OUTPUT.resolve("test-region-roundtrip.jar").toString(),"--names",Build.MAP.toString(),"--reverse",
                "--lib",Build.GAME.toString(),"--lib",Build.universal.toString(),"--lib",core.toString(),"--threads","2");
    }
    // A separate, runnable pair for developers. Never place either JAR in the server template.
    private static void quietStopExample() throws Exception {
        var root=DIR.resolve("examples/quietstop");
        var plugin=classes("quietstop-plugin");
        Build.compile(Build.files(root.resolve("plugin"),".java"),plugin,spigot);
        Files.copy(root.resolve("plugin/plugin.yml"),plugin.resolve("plugin.yml"));
        Build.jar(OUTPUT.resolve("soilquietstop-plugin.jar"),plugin);
        var tests=classes("quietstop-test");
        Build.compile(Build.files(root.resolve("test"),".java"),tests,List.of(plugin));
        Build.tool("soil-quietstop-checks","-ea","-cp",Build.cp(List.of(tests,plugin)),
                "example.quietstop.QuietPeriodTest");
        System.out.print(Files.readString(Build.BUILD.resolve("soil-quietstop-checks.log")));
    }
    private static void placeholderExample() throws Exception {
        // Compile only. Do not expose PlaceholderAPI to Forge's parent class loader
        // or include it in the installer. The server owner installs it as a plugin.
        var entry=new Install.Entry("bfea0f235da9e9d576577215acb50c74bb8122e03dcd988315b61145c7b61727",
                "PlaceholderAPI-2.11.6.jar",
                "https://cdn.modrinth.com/data/lKEzGugV/versions/vkuwyUC6/PlaceholderAPI-2.11.6.jar");
        var cp=new ArrayList<>(spigot);
        cp.add(Install.resolve(entry,CACHE,null).toAbsolutePath());
        var root=DIR.resolve("examples/placeholders");
        var plugin=classes("placeholders-plugin");
        Build.compile(Build.files(root.resolve("plugin"),".java"),plugin,cp);
        Files.copy(root.resolve("plugin/plugin.yml"),plugin.resolve("plugin.yml"));
        Build.jar(OUTPUT.resolve("soilplaceholders-plugin.jar"),plugin);
        var tests=classes("placeholders-test");
        Build.compile(Build.files(root.resolve("test"),".java"),tests,List.of(plugin));
        Build.tool("soil-placeholder-checks","-ea","-cp",Build.cp(List.of(tests,plugin)),
                "example.placeholders.RulesTest",tests.toString());
        System.out.print(Files.readString(Build.BUILD.resolve("soil-placeholder-checks.log")));
    }
    private static void whereExample() throws Exception {
        Path root=DIR.resolve("examples/where");
        var plugin=classes("where-plugin");
        Build.compile(Build.files(root.resolve("plugin"),".java"),plugin,spigot);
        Files.copy(root.resolve("plugin/plugin.yml"),plugin.resolve("plugin.yml"));
        Build.jar(OUTPUT.resolve("soilwhere-plugin.jar"),plugin);
        var mod=classes("where-mod");
        var cp=Build.classpath();
        cp.add(classes("api"));
        Build.compile(Build.files(root.resolve("mod/src"),".java"),mod,cp);
        var named=OUTPUT.resolve("soilwhere-mod-dev.jar");
        Build.jar(named,root.resolve("mod/resources"),mod);
        Build.tool("soil-where-remap","-jar",Build.renamer.toString(),"--input",named.toString(),"--output",
                OUTPUT.resolve("soilwhere-mod.jar").toString(),"--names",Build.MAP.toString(),"--reverse",
                "--lib",Build.GAME.toString(),"--lib",Build.universal.toString(),"--threads","2");
        System.out.println("Built SoilWhere example mod and plugin");
    }
    private static void installer() throws Exception {
        var output=classes("install");
        Build.compile(List.of(DIR.resolve("BridgeLibraries.java"),DIR.resolve("Install.java")),output,List.of());
        Files.copy(DIR.resolve("dependencies.lock"),output.resolve("dependencies.lock"));
        Files.copy(DIR.resolve("public-plugins.lock"),output.resolve("public-plugins.lock"));
        var profileDir=Path.of("META-INF/soil-profiles");
        Files.createDirectories(output.resolve(profileDir));
        try (var files=Files.list(DIR.resolve("runtime-resources").resolve(profileDir))) {
            for (var entry:files.toList()) Files.copy(entry,output.resolve(profileDir).resolve(entry.getFileName()));
        }
        Files.createDirectories(output.resolve("payload"));
        var sums=new StringBuilder();
        for (String name:List.of(RUNTIME,MOD)) {
            var jar=OUTPUT.resolve(name);
            Files.copy(jar,output.resolve("payload").resolve(name));
            sums.append(Install.sha(jar)).append(' ').append(name).append('\n');
        }
        Files.writeString(output.resolve("payload.sha256"),sums);
        Files.createDirectories(output.resolve("META-INF"));
        Files.writeString(output.resolve("META-INF/MANIFEST.MF"),"Manifest-Version: 1.0\r\nMain-Class: Install\r\n\r\n");
        var file=OUTPUT.resolve("soil-plugins-installer.jar");
        Build.jar(file,output);
        System.out.println("Built " + file.getFileName()+" SHA-256 "+Install.sha(file));
    }
    static void serverSetup() throws Exception {
        var core=Build.BUILD.resolve(Build.RELEASE+".jar");
        if (!Files.isRegularFile(core,LinkOption.NOFOLLOW_LINKS)) {
            System.out.println("Build the core first to also generate the server-only setup.");
            return;
        }
        var out=classes("server-setup");
        var setup=Path.of("tools/installer");
        Build.compile(List.of(setup.resolve("Setup.java"),DIR.resolve("BridgeLibraries.java"),
                DIR.resolve("ServerSetup.java")),out,List.of());
        for (var name:List.of("libraries.tsv","runtime.tsv"))
            Files.writeString(out.resolve(name),Files.readString(setup.resolve(name)).replace("\r\n","\n"));
        var entries=Files.readAllLines(DIR.resolve("dependencies.lock")).stream()
                .filter(line->line.startsWith("runtime ")).toList();
        if (entries.size()!=16) throw new IOException("Review the new runtime library list before packaging");
        Files.writeString(out.resolve("dependencies.lock"),String.join("\n",entries)+"\n");
        var sums=new StringBuilder();
        for (var jar:List.of(core,OUTPUT.resolve(MOD),OUTPUT.resolve(RUNTIME))) {
            String dir=jar.getFileName().toString().equals(RUNTIME)?"soil-libs/":"mods/";
            sums.append(Install.sha(jar)).append(' ').append(dir).append(jar.getFileName()).append('\n');
        }
        Files.writeString(out.resolve("server-files.sha256"),sums);
        Files.createDirectories(out.resolve("META-INF"));
        Files.writeString(out.resolve("META-INF/MANIFEST.MF"),"Manifest-Version: 1.0\r\nMain-Class: ServerSetup\r\n\r\n");
        var jar=OUTPUT.resolve("soil-server-setup.jar");
        Build.jar(jar,out);
        System.out.println("Built "+jar.getFileName()+" SHA-256 "+Install.sha(jar));
    }
    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature()!=17 || args.length<1 || args.length>2)
            throw new IllegalArgumentException("Java 17: BridgeBuild <Forge server> [fixtures|test|build]");
        String target=args.length==2 ? args[1] : "build";
        if (!Set.of("fixtures","test","build").contains(target)) throw new IllegalArgumentException(target);
        Files.createDirectories(OUTPUT);
        Files.createDirectories(Build.BUILD);
        Build.setup(Path.of(args[0]));
        dependencies();
        var contract=classes("contract");
        Build.compile(Build.files(DIR.resolve("contract"),".java"),contract,List.of());
        var api=classes("api");
        Build.compile(Build.files(DIR.resolve("contract/dev/soil/api"),".java"),api,List.of());
        Build.jar(OUTPUT.resolve("soil-plugin-api-"+RELEASE+".jar"),api);
        libs.add(api);
        spigot.add(api);
        fixtures();
        if (target.equals("fixtures")) return;
        runtime();
        placeholderExample();
        quietStopExample();
        if (target.equals("test")) return;
        forge();
        regionalTest();
        whereExample();
        installer();
        serverSetup();
    }
}

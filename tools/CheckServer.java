import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Independent, offline allowlist for the single public release attachment. */
class CheckServer {
    static final Path ROOT=Path.of("").toAbsolutePath().normalize();
    static final String PREFIX="Soil-1.20.1/", ZIP="Soil-1.20.1-0.5.9-server.zip";
    static final String CORE="regionforge-1.20.1-0.5.9.jar", MOD="soil-plugins-1.20.1-0.1.5.jar";
    static final String RUNTIME="soil-runtime-1.20.1-0.1.5.jar", SETUP="soil-server-setup.jar";
    static final Map<String,String> JARS=Map.of("mods/"+CORE,CORE,"soil-libs/bridge/"+MOD,MOD,
            "soil-libs/"+RUNTIME,RUNTIME,"regionforge-setup.jar",SETUP);
    static final Set<String> FILES=Set.of("LICENSE","\u5f00\u670d\u8bf4\u660e.txt","eula.txt","server.properties",
            "start.bat","start-forge-only.bat","start.sh","defaultconfigs/forge-server.toml","user_jvm_args.txt",
            "config/regionforge.properties","plugins/");
    static final String PARAMETERS="fernflower_abstract_parameter_names.txt", CLASSPATH="soil-classpath.sha256";
    static final String CMILIB="META-INF/soil-adapters/cmilib/members.txt", WORLDEDIT="META-INF/soil-adapters/worldedit/plugin.sha256";
    static final String EDIT_PATH="META-INF/soil-adapters/worldedit/", EDIT_ADAPTER=EDIT_PATH+"dev/soil/worldedit/SoilAdapter";
    static final Set<String> BOOT_CLASSES=Set.of("ServerSetup.class","BridgeLibraries.class","BridgeLibraries$Entry.class",
            "Setup.class","Setup$Artifact.class","Setup$Network.class","Setup$RangeReader.class");
    static final Set<String> ADAPTERS=Set.of("dev/soil/runtime/PlayerAdapter.class","dev/soil/runtime/v1_20_R1/ServerAdapter.class",
            "dev/soil/runtime/CmiNative.class","org/bukkit/craftbukkit/entity/CraftHumanEntity.class",
            EDIT_ADAPTER+".class",EDIT_ADAPTER+"$1.class",EDIT_ADAPTER+"$Native.class");
    static final byte[] JAVA17=HexFormat.of().parseHex("cafebabe0000003d");
    static final Map<String,String> SOURCES=Map.of(CORE,"src/main/resources",MOD,"plugin-bridge/forge/resources",
            RUNTIME,"plugin-bridge/runtime-resources");
    static final Map<String,Set<String>> RESOURCES=Map.of(
            CORE,Set.of("META-INF/MANIFEST.MF","META-INF/mods.toml","pack.mcmeta","regionforge.mixins.json",PARAMETERS),
            MOD,Set.of("META-INF/MANIFEST.MF","META-INF/mods.toml","pack.mcmeta","soilplugins.mixins.json",
                    "data/soilplugins/chat_type/formatted.json",PARAMETERS,CLASSPATH),
            RUNTIME,Set.of("META-INF/services/org.bukkit.plugin.PluginLoader","META-INF/soil-profiles/authme.properties",
                    "META-INF/soil-profiles/authme-5.7.0.lock","META-INF/soil-profiles/authme-6.1.0-spigot-legacy.lock",
                    CMILIB,WORLDEDIT));
    static void check(boolean ok,String reason) throws IOException {
        if (!ok) throw new IOException(reason);
    }
    static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    static String text(byte[] bytes) { return new String(bytes,StandardCharsets.UTF_8).replace("\r\n","\n"); }
    static List<String> dependencies() throws IOException {
        return Files.readAllLines(ROOT.resolve("plugin-bridge/dependencies.lock"));
    }
    // The test drivers share production packages. Restrict top-level classes
    // to production sources, then admit their compiler-generated nested types.
    static void sources(Set<String> classes,String directory,String pkg) throws IOException {
        Path base=ROOT.resolve(directory);
        try(var files=Files.walk(base.resolve(pkg))) {
            for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                check(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS),"Invalid class source "+file);
                classes.add(base.relativize(file).toString().replace('\\','/').replaceFirst("\\.java$",".class"));
            }
        }
    }
    static Set<String> projectClasses(String name) throws IOException {
        var classes=new TreeSet<String>();
        switch(name) {
            case CORE -> {
                sources(classes,"src/main/java","dev/regionforge");
                classes.addAll(List.of("dev/regionforge/RegionForge.class","dev/regionforge/api/RegionScheduler.class",
                        "dev/regionforge/api/RegionTask.class","dev/regionforge/runtime/ActorTicks$ProtectedFalling.class",
                        "dev/regionforge/runtime/ActorTicks$ProtectedPath.class",
                        "dev/regionforge/runtime/ScheduledCallbacks$ProtectedGravity.class"));
            }
            case MOD -> {
                sources(classes,"plugin-bridge/contract","dev/soil/api");
                sources(classes,"plugin-bridge/contract","dev/soil/contract");
                sources(classes,"plugin-bridge/forge/src","dev/soil/forge");
                classes.addAll(List.of("dev/soil/forge/SoilPlugins.class","dev/soil/api/Soil.class",
                        "dev/soil/api/Soil$Endpoint.class","dev/soil/api/Soil$BlockClick.class",
                        "dev/soil/api/Soil$Subscription.class","dev/soil/api/Soil$PermissionSource.class",
                        "dev/soil/api/Soil$PermissionLink.class","dev/soil/contract/Bridge.class",
                        "dev/soil/contract/Bridge$Host.class","dev/soil/contract/Bridge$Hit.class",
                        "dev/soil/contract/Bridge$Interaction.class","dev/soil/contract/Bridge$Use.class",
                        "dev/soil/contract/Bridge$UseResult.class"));
            }
            case RUNTIME -> {
                sources(classes,"plugin-bridge/runtime","dev/soil/runtime");
                classes.add("dev/soil/runtime/PluginRuntime.class");
                classes.addAll(ADAPTERS);
            }
            case SETUP -> classes.addAll(BOOT_CLASSES);
            default -> throw new IOException("Unknown server JAR "+name);
        }
        return classes;
    }
    // Read only class identity and symbolic class references, never load the
    // inspected code. A Java 17 nest host names its generated members in the
    // constant pool. A matching filename prefix alone does not prove membership.
    static void checkClass(String name,String item,byte[] bytes,Set<String> classes) throws IOException {
        String label=name+" / "+item;
        int split=item.indexOf('$');
        if(!classes.contains(item)) {
            String host=split<0?"":item.substring(0,split)+".class";
            check(split>0 && classes.contains(host) && !ADAPTERS.contains(host) && !BOOT_CLASSES.contains(host)
                    && item.substring(split).matches("(?:\\$\\w+)+\\.class"),"Unexpected project class "+label);
        }
        var in=new DataInputStream(new ByteArrayInputStream(bytes));
        check(Arrays.equals(in.readNBytes(JAVA17.length),JAVA17),"Invalid Java 17 class "+label);
        int count=in.readUnsignedShort();
        String[] utf=new String[count];
        int[] refs=new int[count];
        for(int i=1;i<count;i++) switch(in.readUnsignedByte()) {
            case 1 -> utf[i]=in.readUTF();
            case 7 -> refs[i]=in.readUnsignedShort();
            case 8,16,19,20 -> in.skipNBytes(2);
            case 3,4,9,10,11,12,17,18 -> in.skipNBytes(4);
            case 5,6 -> { in.skipNBytes(8); i++; }
            case 15 -> in.skipNBytes(3);
            default -> throw new IOException("Invalid class constant "+label);
        }
        in.readUnsignedShort(); // access flags
        int self=in.readUnsignedShort();
        String type=item.substring(item.startsWith(EDIT_PATH)?EDIT_PATH.length():0,item.length()-6);
        check(self<count && refs[self]<count && type.equals(utf[refs[self]]),"Wrong class path "+label);
        if(split<0 && !ADAPTERS.contains(item) && !BOOT_CLASSES.contains(item)) {
            String prefix=type+"$";
            for(int ref:refs) if(ref!=0 && ref<count && utf[ref]!=null && utf[ref].startsWith(prefix))
                classes.add(utf[ref]+".class");
        }
    }
    static void checkResource(String name,String item,byte[] data,Map<String,String> digests) throws Exception {
        if (item.equals(CLASSPATH)) {
            var lines=new ArrayList<String>();
            for (String line:dependencies()) if (line.startsWith("runtime ")) {
                String[] parts=line.split(" ");
                check(parts.length==4,"Invalid runtime dependency");
                lines.add(parts[1]+" "+parts[2]);
            }
            check(lines.size()==16 && digests.containsKey(RUNTIME),"Incomplete bridge classpath");
            lines.add(digests.get(RUNTIME)+" "+RUNTIME);
            check(Arrays.equals(data,(String.join("\n",lines)+"\n").getBytes(StandardCharsets.UTF_8)),"Bridge classpath differs");
        } else if (item.equals(WORLDEDIT)) {
            var pins=dependencies().stream().filter(s->s.startsWith("test ") && s.contains(" worldedit-bukkit-"))
                    .map(s->s.split(" ")[1]).toList();
            check(pins.size()==1 && pins.get(0).matches("[a-f0-9]{64}") && text(data).equals(pins.get(0)),
                    "WorldEdit adapter lock differs");
        } else if (item.equals(CMILIB)) {
            // Sorted SRG mapping generated by BridgeBuild.cmiAdapter for the pinned 1.20.1 Forge installation.
            check(hash(data).equals("90bc8c35c66dadb6675cf715f932e4e12f84c6b38ead60a3d89bc70e3b885b85"),
                    "CMILib member map differs");
        } else if (item.equals(PARAMETERS)) {
            // Remapping generates this file from the project's current abstract methods.
            String prefix=name.equals(CORE)?"dev/regionforge/":"dev/soil/";
            var rows=text(data).lines().toList();
            check(!rows.isEmpty() && rows.stream().allMatch(s->s.startsWith(prefix) &&
                    s.matches("[\\w$/]+ [\\w$]+ \\([\\w$;/\\[]*\\)[\\w$;/\\[]+( var[0-9]+)*")),
                    "Unexpected remapper metadata "+name);
        } else {
            Path source=ROOT.resolve(SOURCES.get(name)).resolve(item);
            check(Files.isRegularFile(source,LinkOption.NOFOLLOW_LINKS) && Arrays.equals(data,Files.readAllBytes(source)),
                    "Resource differs "+name+" / "+item);
        }
    }
    static void checkJar(String name,byte[] data,Map<String,String> digests) throws Exception {
        var entries=new HashSet<String>();
        var required=new HashSet<>(RESOURCES.getOrDefault(name,Set.of()));
        var classes=projectClasses(name);
        try (var jar=new ZipInputStream(new ByteArrayInputStream(data))) {
            for (ZipEntry entry;(entry=jar.getNextEntry())!=null;) {
                String item=entry.getName(), lower=item.toLowerCase(Locale.ROOT);
                check(entries.add(item) && !item.contains("..") && !item.contains("\\") && !item.startsWith("/") &&
                        !lower.endsWith(".jar") && !lower.endsWith(".zip") && !lower.endsWith("plugin.yml") &&
                        !lower.endsWith("bungee.yml") && !lower.contains("public-plugins") && !lower.startsWith("payload/"),
                        "Unexpected nested member "+name+" / "+item);
                if (item.endsWith(".class")) {
                    checkClass(name,item,jar.readAllBytes(),classes);
                    continue;
                }
                if (!name.equals(SETUP)) {
                    if (entry.isDirectory()) check(jar.read()==-1,"Nonempty nested directory "+item);
                    else {
                        check(required.remove(item),"Unexpected project resource "+name+" / "+item);
                        checkResource(name,item,jar.readAllBytes(),digests);
                    }
                    continue;
                }
                check(Set.of("META-INF/MANIFEST.MF","dependencies.lock","runtime.tsv","libraries.tsv","server-files.sha256")
                        .contains(item),
                        "Unexpected bootstrap contents "+item);
                if (item.equals("dependencies.lock")) {
                    var lines=text(jar.readAllBytes()).lines().toList();
                    var expected=dependencies().stream().filter(s->s.startsWith("runtime ")).toList();
                    check(lines.size()==16 && lines.equals(expected),"Bootstrap library list differs");
                } else if (item.endsWith(".tsv")) {
                    check(text(jar.readAllBytes()).equals(text(Files.readAllBytes(ROOT.resolve("tools/installer/"+item)))),
                            "Forge lock differs "+item);
                } else if (item.equals("server-files.sha256")) {
                    var lines=text(jar.readAllBytes()).lines().toList();
                    check(lines.size()==3 && new HashSet<>(lines).equals(Set.of(digests.get(CORE)+" mods/"+CORE,
                            digests.get(MOD)+" mods/"+MOD,digests.get(RUNTIME)+" soil-libs/"+RUNTIME)),
                            "Local setup would load different server files");
                } else if (item.equals("META-INF/MANIFEST.MF")) {
                    check(text(jar.readAllBytes()).contains("\nMain-Class: ServerSetup\n"),"Unexpected launch class");
                }
            }
        }
        check(required.isEmpty(),"Missing project resources "+name+" / "+required);
        for (String dir:entries) if (dir.endsWith("/"))
            check(entries.stream().anyMatch(s->!s.endsWith("/") && s.startsWith(dir)),"Unexpected nested directory "+dir);
        if (name.equals(SETUP)) check(entries.containsAll(classes) && entries.containsAll(List.of("META-INF/MANIFEST.MF",
                "dependencies.lock","runtime.tsv","libraries.tsv","server-files.sha256")),"Incomplete server bootstrap");
        else for(String item:classes) check(entries.contains(item),"Missing project class "+name+" / "+item);
        for(String item:entries) if(item.endsWith(".class"))
            check(classes.contains(item),"Unexpected project class "+name+" / "+item);
    }
    public static void main(String[] args) throws Exception {
        if (args.length!=1) throw new IllegalArgumentException("java tools/CheckServer.java <release-directory>");
        Path dir=Path.of(args[0]).toRealPath(), file=dir.resolve(ZIP);
        try (var stream=Files.list(dir)) {
            check(stream.toList().equals(List.of(file)) && Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS),
                    "Only "+ZIP+" may be published");
        }
        var proofs=Files.readString(ROOT.resolve("plugin-bridge/common-results.json"));
        var digests=new TreeMap<String,String>();
        byte[] config=null;
        var required=new HashSet<>(FILES);
        required.addAll(JARS.keySet());
        try (var zip=new ZipFile(file.toFile())) {
            var entries=zip.entries();
            while (entries.hasMoreElements()) {
                var e=entries.nextElement();
                String key=e.getName();
                check(key.startsWith(PREFIX),"Wrong server root "+key);
                String name=key.substring(PREFIX.length());
                check(required.remove(name),"Extra or duplicate archive entry "+key);
                if (name.equals("plugins/")) {
                    check(e.isDirectory() && e.getSize()==0,"plugins/ must be empty");
                    continue;
                }
                check(!e.isDirectory() && e.getSize()>0 && e.getSize()<16_000_000,"Invalid file "+name);
                byte[] data;
                try (var in=zip.getInputStream(e)) { data=in.readAllBytes(); }
                if (JARS.containsKey(name)) {
                    String jar=JARS.get(name), digest=hash(data);
                    Path actual=ROOT.resolve(jar.equals(CORE)?"build":"plugin-bridge/build").resolve(jar);
                    check(Files.isRegularFile(actual,LinkOption.NOFOLLOW_LINKS) &&
                            hash(Files.readAllBytes(actual)).equals(digest) &&
                            proofs.contains("\""+jar+"\": \""+digest+"\""),"File outside tested build "+jar);
                    digests.put(jar,digest);
                    continue;
                }
                String body=text(data);
                if (name.endsWith(".sh")) check(Arrays.equals(data,body.getBytes(StandardCharsets.UTF_8)),
                        "Shell script requires LF line endings");
                if (name.endsWith(".bat")) check(Arrays.equals(data,body.replace("\n","\r\n").getBytes(StandardCharsets.UTF_8)),
                        "Batch file requires CRLF line endings");
                if (name.equals("config/regionforge.properties")) {
                    config=data;
                    continue;
                }
                Path src=ROOT.resolve(name.equals("\u5f00\u670d\u8bf4\u660e.txt")?"plugin-bridge/server/SERVER-ONLY.txt":
                        name.equals("LICENSE")?"LICENSE":"server/"+name);
                check(body.equals(text(Files.readAllBytes(src))),"Unexpected content "+name);
                if (name.equals("eula.txt")) check(body.lines().filter(s->s.startsWith("eula=")).toList()
                        .equals(List.of("eula=false")),"EULA preset");
                if (name.equals("server.properties")) check(body.lines().toList().containsAll(List.of("server-ip=127.0.0.1",
                        "online-mode=true","enable-rcon=false","enable-query=false")),"Unsafe launch defaults");
            }
            check(required.isEmpty(),"Missing server files "+required);
            // Read the defaults from the locally built and hash-checked core, never from an untrusted ZIP.
            var core=ROOT.resolve("build").resolve(CORE);
            try (var loader=new java.net.URLClassLoader(new java.net.URL[]{core.toUri().toURL()},
                    ClassLoader.getPlatformClassLoader())) {
                var defaults=(String)loader.loadClass("dev.regionforge.core.Settings").getField("DEFAULTS").get(null);
                check(Arrays.equals(config,defaults.getBytes(StandardCharsets.UTF_8)),"Modified parallel configuration");
            }
            for (var jar:JARS.entrySet()) try (var in=zip.getInputStream(zip.getEntry(PREFIX+jar.getKey()))) {
                checkJar(jar.getValue(),in.readAllBytes(),digests);
            }
        }
        System.out.println("PASS one server ZIP, empty plugins/, inactive bridge, no plugin JARs, no presets, verified checksums");
        System.out.println(hash(Files.readAllBytes(file))+"  "+ZIP);
    }
}

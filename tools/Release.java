import java.io.*;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.jar.JarFile;
import java.util.zip.*;

/**
 * Allowlist-only packaging. ZIP distributions contain only project files.
 * The optional local installation is populated with the verified libraries
 * from a vanilla Forge install, never with that server's settings or saves.
 */
class Release {
    static final String VERSION = "1.20.1-0.5.8";
    static final String MOD = "regionforge-" + VERSION + ".jar";
    static final String NAME = "RegionForge-1.20.1";
    static final String SETUP = "regionforge-setup.jar";
    static final Path ROOT = Path.of("").toAbsolutePath().normalize();
    static final Path BUILD = ROOT.resolve("build");
    static final Set<String> IGNORE = Set.of(".git",".work","dist","build","node_modules",".idea",".DS_Store","Thumbs.db");
    static final LocalDateTime FIXED = LocalDateTime.of(2025,1,1,0,0);

    static String hash(Path file) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        try (var data = new DigestInputStream(Files.newInputStream(file),sha)) {
            data.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(sha.digest());
    }
    static String rel(Path p) { return p.toString().replace('\\','/'); }
    static List<Path> files(Path root) throws IOException {
        if (!Files.isDirectory(root) || Files.isSymbolicLink(root)) throw new FileNotFoundException(root.toString());
        List<Path> list = new ArrayList<>();
        try (var entries = Files.newDirectoryStream(root)) {
            for (var file : entries) {
                if (IGNORE.contains(file.getFileName().toString())) continue;
                if (Files.isSymbolicLink(file)) throw new IOException("Symlink in input " + file);
                if (Files.isDirectory(file)) list.addAll(files(file));
                else if (Files.isRegularFile(file)) list.add(file);
            }
        }
        list.sort(Comparator.comparing(Release::rel));
        return list;
    }
    static void copy(Path input, Path output) throws IOException {
        Files.createDirectories(output.getParent());
        if (input.toString().endsWith(".bat") || input.toString().endsWith(".sh")) {
            String text = Files.readString(input).replace("\r\n","\n");
            if (input.toString().endsWith(".bat")) text = text.replace("\n","\r\n");
            Files.writeString(output, text, StandardOpenOption.CREATE_NEW);
        } else Files.copy(input, output);
    }
    // Keep the operating and interop guides readable in an offline server ZIP.
    // Only source files and raw evidence outside this small set point to the repository.
    static void manuals(Path local) throws IOException {
        var included=Set.of("README.md","docs/OPERATIONS.md","docs/API.md","docs/VALIDATION.md","docs/BENCHMARK.html",
                "docs/PLAYERS.html","docs/PLUGINS.html","docs/SERVER-TESTING.md","docs/TRAVEL.html",
                "plugin-bridge/README.md","plugin-bridge/COMMON.md","plugin-bridge/INTEROP.md","plugin-bridge/VALIDATION.md",
                "plugin-bridge/examples/where/README.md","plugin-bridge/examples/placeholders/README.md",
                "plugin-bridge/examples/quietstop/README.md","plugin-bridge/NOTICE.md");
        var link=java.util.regex.Pattern.compile("(\\[[^\\]\\n]+\\]\\()([^\\s()]+)(\\))");
        for (String doc:included) {
            Path source=ROOT.resolve(doc),dest=local.resolve(doc);
            if (!doc.endsWith(".md")) { copy(source,dest); continue; }
            String text=Files.readString(source);
            var matcher=link.matcher(text);
            var output=new StringBuilder();
            while (matcher.find()) {
                String target=matcher.group(2);
                if (target.startsWith("#") || target.startsWith("https://") || target.startsWith("http://")) continue;
                String[] parts=target.split("#",2);
                Path file=source.getParent().resolve(parts[0]).normalize();
                boolean folder=Files.isDirectory(file,LinkOption.NOFOLLOW_LINKS);
                if (!file.startsWith(ROOT) || (!folder && !Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)))
                    throw new IOException("Missing documentation link "+doc+" -> "+target);
                String name=rel(ROOT.relativize(file));
                if (included.contains(name)) continue;
                String url="https://github.com/Relic0Star/soil/"+(folder?"tree":"blob")+"/develop/"+name+
                        (parts.length==2?"#"+parts[1]:"");
                matcher.appendReplacement(output,java.util.regex.Matcher.quoteReplacement(matcher.group(1)+url+")"));
            }
            matcher.appendTail(output);
            Files.createDirectories(dest.getParent());
            Files.writeString(dest,output,StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);
        }
    }
    static void tree(Path from, Path to) throws IOException {
        for (var path : files(from)) copy(path, to.resolve(from.relativize(path)));
    }
    static void archive(Path target, String parent, Map<String,Path> inputs) throws Exception {
        archive(target,parent,inputs,Map.of());
    }
    static void archive(Path target,String parent,Map<String,Path> inputs,Map<String,byte[]> generated) throws Exception {
        try (var out = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)))) {
            out.setLevel(9);
            for (var entry : inputs.entrySet()) {
                var name = entry.getKey();
                if (name.startsWith("/") || name.contains("../") || name.startsWith("libraries/")
                        || name.contains("/libraries/") || name.startsWith(".work/") || name.contains("test-results/")
                        || name.endsWith(".log") || name.endsWith(".class") || name.contains("node_modules/"))
                    throw new IOException("Unexpected archive member " + name);
                var e = new ZipEntry(parent + "/" + name);
                e.setTimeLocal(FIXED);
                out.putNextEntry(e);
                Files.copy(entry.getValue(),out);
                out.closeEntry();
            }
            for (var entry:generated.entrySet()) {
                var e=new ZipEntry(parent+"/"+entry.getKey());
                e.setTimeLocal(FIXED);
                out.putNextEntry(e);
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        System.out.println(target.getFileName() + "  " + Files.size(target) + " bytes");
    }
    // Only source directories are walked. The bridge also has downloads,
    // build output and disposable lab folders which must never enter a ZIP.
    static void pluginSources(Map<String,Path> sources) throws IOException {
        Path base=ROOT.resolve("plugin-bridge");
        if (Files.isSymbolicLink(base)) throw new IOException("Linked bridge source");
        for (String name:List.of(".gitattributes",".gitignore","BridgeBuild.java","Install.java","build.ps1","build.sh",
                "BridgeLibraries.java","ServerSetup.java","server/SERVER-ONLY.txt",
                "dependencies.lock","public-plugins.lock","README.md","COMMON.md","NOTICE.md","INTEROP.md",
                "TESTING.md","VALIDATION.md","test-results.json","common-results.json",
                "server/install-plugins.bat","server/install-plugins.sh","server/INSTALL-PLUGINS.txt")) {
            Path file=base.resolve(name);
            if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing bridge input "+name);
            sources.put("plugin-bridge/"+name,file);
        }
        for (String dir:List.of("forge","runtime","contract","runtime-resources","adapters","test","test-driver","test-mod","test-region","examples")) {
            for (var file:files(base.resolve(dir))) {
                String name=rel(base.relativize(file));
                if (!name.endsWith(".java") && !name.endsWith(".mjs") && !name.endsWith(".yml") &&
                        !name.endsWith("/resources/pack.mcmeta") && !name.endsWith("/resources/META-INF/mods.toml") &&
                        !Set.of("test/common-plugins.json","forge/resources/soilplugins.mixins.json",
                                "forge/resources/META-INF/MANIFEST.MF","forge/resources/data/soilplugins/chat_type/formatted.json",
                                "runtime-resources/META-INF/soil-profiles/authme.properties",
                                "runtime-resources/META-INF/soil-profiles/authme-5.7.0.lock",
                                "runtime-resources/META-INF/soil-profiles/authme-6.1.0-spigot-legacy.lock").contains(name) &&
                        !name.equals("test/plugins.json") && !name.equals("examples/where/README.md") &&
                        !name.equals("examples/placeholders/README.md") && !name.equals("examples/quietstop/README.md") &&
                        !name.equals("runtime-resources/META-INF/services/org.bukkit.plugin.PluginLoader"))
                    throw new IOException("Unexpected bridge source "+name);
                sources.put("plugin-bridge/"+name,file);
            }
        }
    }
    static Path example(Path out,String name,String folder,Map<String,Path> jars,Map<String,Path> sources)
            throws Exception {
        var files=new TreeMap<>(jars);
        files.put("LICENSE",ROOT.resolve("LICENSE"));
        String prefix="plugin-bridge/examples/"+folder+"/";
        sources.forEach((key,file)->{
            if (key.startsWith(prefix)) {
                String relative=key.substring(prefix.length());
                files.put(relative.equals("README.md") ? relative : "src/"+relative,file);
            }
        });
        Path target=out.resolve(name+".zip");
        archive(target,name,files);
        return target;
    }
    static void cleanServer(Path server) throws Exception {
        if (!Files.readString(server.resolve("eula.txt")).contains("\neula=false") ||
            !Files.readString(server.resolve("server.properties")).contains("\nonline-mode=true") ||
            !Files.readString(server.resolve("server.properties")).contains("\nserver-ip=127.0.0.1"))
            throw new IOException("Invalid initial settings");
        for (String forbidden : List.of("world","logs","ops.json",".regionforge-test-only",".regionforge","usercache.json","crash-reports"))
            if (Files.exists(server.resolve(forbidden))) throw new IOException("Refused " + forbidden);
        if (!files(server.resolve("mods")).equals(List.of(server.resolve("mods").resolve(MOD))))
            throw new IOException("Unexpected test mods");
        try (var jar = new JarFile(server.resolve("mods").resolve(MOD).toFile())) {
            if (jar.getEntry("dev/regionforge/RegionForge.class") == null || jar.stream().anyMatch(e ->
                    e.getName().endsWith(".class") && !e.getName().startsWith("dev/regionforge/")))
                throw new IOException("Invalid mod artifact");
        }
    }
    static void verify(Path server) throws Exception {
        var p = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-jar",SETUP,"--verify").directory(server.toFile()).inheritIO().start();
        if (p.waitFor() != 0) throw new IOException("Failed to validate local installation");
    }

    // The public server ZIP has a fixed inventory. No test server, plugin
    // catalog, installer preset, example, source bundle or report is copied.
    static Map<String,Path> serverBinaries() {
        var bridge=ROOT.resolve("plugin-bridge/build");
        String runtime="soil-runtime-1.20.1-0.1.4.jar", mod="soil-plugins-1.20.1-0.1.4.jar";
        return Map.of("mods/"+MOD,BUILD.resolve(MOD),SETUP,bridge.resolve("soil-server-setup.jar"),
                "soil-libs/"+runtime,bridge.resolve(runtime),"soil-libs/bridge/"+mod,bridge.resolve(mod));
    }
    static void serverArchive(Path target,Map<String,Path> binaries) throws Exception {
        var files=new TreeMap<>(binaries);
        files.put("LICENSE",ROOT.resolve("LICENSE"));
        files.put("\u5f00\u670d\u8bf4\u660e.txt",ROOT.resolve("plugin-bridge/server/SERVER-ONLY.txt"));
        for (String name:List.of("start.bat","start.sh","start-forge-only.bat","eula.txt","server.properties",
                "user_jvm_args.txt","defaultconfigs/forge-server.toml")) files.put(name,ROOT.resolve("server").resolve(name));
        for (var file:files.values()) if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Missing regular server file "+file);
        var settings=new Properties();
        for (String name:List.of("eula.txt","server.properties")) {
            try (var reader=Files.newBufferedReader(files.get(name))) { settings.load(reader); }
        }
        for (var pair:Map.of("eula","false","server-ip","127.0.0.1","online-mode","true","enable-rcon","false",
                "enable-query","false").entrySet()) if (!pair.getValue().equals(settings.getProperty(pair.getKey())))
            throw new IOException("Invalid default setting "+pair.getKey());
        var generated=new TreeMap<String,byte[]>();
        generated.put("plugins/",new byte[0]);
        try (var cl=new URLClassLoader(new java.net.URL[]{BUILD.resolve(MOD).toUri().toURL()})) {
            String defaults=(String)cl.loadClass("dev.regionforge.core.Settings").getField("DEFAULTS").get(null);
            generated.put("config/regionforge.properties",defaults.getBytes(StandardCharsets.UTF_8));
        }
        for (var name:List.of("start.bat","start.sh","start-forge-only.bat")) {
            String text=Files.readString(files.remove(name)).replace("\r\n","\n");
            if (name.endsWith(".bat")) text=text.replace("\n","\r\n");
            generated.put(name,text.getBytes(StandardCharsets.UTF_8));
        }
        archive(target,"Soil-1.20.1",files,generated);
    }
    static void serverOnly(Path out) throws Exception {
        var binaries=serverBinaries();
        String proof=Files.readString(ROOT.resolve("plugin-bridge/common-results.json"));
        for (var jar:binaries.values()) {
            if (!Files.isRegularFile(jar,LinkOption.NOFOLLOW_LINKS) ||
                    !proof.contains("\""+jar.getFileName()+"\": \""+hash(jar)+"\""))
                throw new IOException("Untested server binary. Check the release test results for "+jar.getFileName());
        }
        var zip=out.resolve("Soil-"+VERSION+"-server.zip");
        serverArchive(zip,binaries);
        System.out.println(hash(zip)+"  "+zip.getFileName());
    }
    public static void main(String[] args) throws Exception {
        if (args.length < 1 || args.length > 3 || (args.length>=2 && args[1].startsWith("--"))
                || (args.length==3 && !Set.of("--plugins","--server-only").contains(args[2])))
            throw new IllegalArgumentException("java tools/Release.java <Forge-server-directory> [new-output-directory] [--plugins|--server-only]");
        boolean withPlugins=args.length==3 && args[2].equals("--plugins");
        Path base = Path.of(args[0]).toRealPath();
        Path out = Path.of(args.length >= 2 ? args[1] : "dist").toAbsolutePath().normalize();
        if (Files.exists(out)) throw new IOException("Choose a new output folder. Existing servers are never overwritten: " + out);
        for (var root : List.of("src","tools","test","docs","server","plugin-bridge")) if (out.startsWith(ROOT.resolve(root)))
            throw new IOException("Cannot package into own source directory");
        if (out.startsWith(base.resolve("libraries"))) throw new IOException("Invalid output under libraries");
        Files.createDirectories(out);
        if (args.length==3 && args[2].equals("--server-only")) { serverOnly(out); return; }
        var local = out.resolve(NAME);
        tree(ROOT.resolve("server"),local);
        copy(ROOT.resolve("LICENSE"), local.resolve("LICENSE"));
        copy(BUILD.resolve(MOD), out.resolve(MOD));
        copy(BUILD.resolve(MOD), local.resolve("mods").resolve(MOD));
        copy(BUILD.resolve(SETUP), local.resolve(SETUP));
        try (var cl = new URLClassLoader(new java.net.URL[]{BUILD.resolve(MOD).toUri().toURL()})) {
            String defaults = (String)cl.loadClass("dev.regionforge.core.Settings").getField("DEFAULTS").get(null);
            Files.createDirectories(local.resolve("config"));
            Files.writeString(local.resolve("config/regionforge.properties"),defaults,StandardOpenOption.CREATE_NEW);
        }
        manuals(local);
        cleanServer(local);
        var distribution = new TreeMap<String, Path>();
        for (var file : files(local)) distribution.put(rel(local.relativize(file)),file);
        Path zip = out.resolve("RegionForge-" + VERSION + "-server.zip");
        archive(zip, NAME, distribution);
        var sources = new TreeMap<String, Path>();
        for (String dir : List.of("src", "tools", "test", "server", "docs"))
            for (var file : files(ROOT.resolve(dir))) sources.put(rel(ROOT.relativize(file)),file);
        for (String f : List.of(".gitignore", ".gitattributes", "LICENSE", "README.md")) sources.put(f,ROOT.resolve(f));
        pluginSources(sources);
        Path source = out.resolve("RegionForge-" + VERSION + "-source.zip");
        archive(source, "RegionForge", sources);
        var outputs=new ArrayList<>(List.of(out.resolve(MOD),zip,source,local.resolve(SETUP)));
        if (withPlugins) {
            // Keep the original empty distribution and preinstalled tree unchanged.
            var bridge=ROOT.resolve("plugin-bridge");
            var installer=bridge.resolve("build/soil-plugins-installer.jar");
            var api=bridge.resolve("build/soil-plugin-api-1.20.1-0.1.4.jar");
            String evidence=Files.readString(bridge.resolve("common-results.json"));
            var whereMod=bridge.resolve("build/soilwhere-mod.jar");
            var wherePlugin=bridge.resolve("build/soilwhere-plugin.jar");
            var placeholders=bridge.resolve("build/soilplaceholders-plugin.jar");
            var stop=bridge.resolve("build/soilquietstop-plugin.jar");
            for (var file:List.of(installer,api,BUILD.resolve(MOD),whereMod,wherePlugin,placeholders,stop)) {
                if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) ||
                        !evidence.contains("\""+file.getFileName()+"\": \""+hash(file)+"\""))
                    throw new IOException("Expected the tested bridge and core binaries, check "+file);
            }
            var optional=new TreeMap<>(distribution);
            for (var file:List.of(installer,api)) {
                Path target=out.resolve(file.getFileName());
                copy(file,target);
                outputs.add(target);
            }
            optional.put("soil-plugins-installer.jar",out.resolve(installer.getFileName()));
            for (String file:List.of("install-plugins.bat","install-plugins.sh","INSTALL-PLUGINS.txt")) {
                Path normalized=out.resolve("plugin-scripts").resolve(file);
                copy(bridge.resolve("server").resolve(file),normalized);
                optional.put(file,normalized);
            }
            Path bundle=out.resolve("Soil-"+VERSION+"-plugins-0.1.4.zip");
            archive(bundle,"Soil-1.20.1",optional);
            outputs.add(bundle);
            outputs.add(example(out,"SoilWhere-1.0.0","where",
                    Map.of("mods/soilwhere-mod.jar",whereMod,"plugins/soilwhere-plugin.jar",wherePlugin),sources));
            outputs.add(example(out,"SoilPlaceholders-1.0.0","placeholders",
                    Map.of("plugins/soilplaceholders-plugin.jar",placeholders),sources));
            outputs.add(example(out,"SoilQuietStop-1.0.0","quietstop",
                    Map.of("plugins/soilquietstop-plugin.jar",stop),sources));
        }
        // Copy only the library files from the verified empty baseline. No run
        // scripts, test plugins, profiles, EULA state, world, or operator lists.
        Path libs = base.resolve("libraries");
        Set<String> allow = new TreeSet<>();
        for(String line:Files.readAllLines(ROOT.resolve("tools/installer/runtime.tsv"))) {
            if (!line.startsWith("#") && !line.isBlank()) allow.add(line.split("\t")[2]);
        }
        allow.addAll(List.of(
            "net/minecraftforge/forge/1.20.1-47.4.32/win_args.txt",
            "net/minecraftforge/forge/1.20.1-47.4.32/unix_args.txt",
            "net/minecraft/server/1.20.1-20230612.114412/server-1.20.1-20230612.114412-mappings.txt",
            "de/oceanlabs/mcp/mcp_config/1.20.1-20230612.114412/mcp_config-1.20.1-20230612.114412-mappings-merged.txt"));
        for(String s : allow) copy(libs.resolve(s),local.resolve("libraries").resolve(s));
        verify(local);
        cleanServer(local);
        StringBuilder sums = new StringBuilder();
        for (var file : outputs)
            sums.append(hash(file)).append("  ").append(rel(out.relativize(file))).append('\n');
        Files.writeString(out.resolve("SHA256SUMS.txt"),sums,StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);
        System.out.println(sums + "Local server: " + local);
    }
}

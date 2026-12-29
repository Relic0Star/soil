import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Independent, offline allowlist for the single public release attachment. */
class CheckServer {
    static final Path ROOT=Path.of("").toAbsolutePath().normalize();
    static final String PREFIX="Soil-1.20.1/", ZIP="Soil-1.20.1-0.5.8-server.zip";
    static final String CORE="regionforge-1.20.1-0.5.8.jar", MOD="soil-plugins-1.20.1-0.1.4.jar";
    static final String RUNTIME="soil-runtime-1.20.1-0.1.4.jar", SETUP="soil-server-setup.jar";
    static final Map<String,String> JARS=Map.of("mods/"+CORE,CORE,"soil-libs/bridge/"+MOD,MOD,
            "soil-libs/"+RUNTIME,RUNTIME,"regionforge-setup.jar",SETUP);
    static final Set<String> FILES=Set.of("LICENSE","\u5f00\u670d\u8bf4\u660e.txt","eula.txt","server.properties",
            "start.bat","start-forge-only.bat","start.sh","defaultconfigs/forge-server.toml","user_jvm_args.txt",
            "config/regionforge.properties","plugins/");
    static void check(boolean ok,String reason) throws IOException {
        if (!ok) throw new IOException(reason);
    }
    static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    static String text(byte[] bytes) { return new String(bytes,StandardCharsets.UTF_8).replace("\r\n","\n"); }
    static void checkJar(String name,byte[] data,Map<String,String> digests) throws Exception {
        var entries=new HashSet<String>();
        try (var jar=new ZipInputStream(new ByteArrayInputStream(data))) {
            for (ZipEntry entry;(entry=jar.getNextEntry())!=null;) {
                String item=entry.getName(), lower=item.toLowerCase(Locale.ROOT);
                check(entries.add(item) && !item.contains("..") && !item.contains("\\") && !item.startsWith("/") &&
                        !lower.endsWith(".jar") && !lower.endsWith(".zip") && !lower.endsWith("plugin.yml") &&
                        !lower.endsWith("bungee.yml") && !lower.contains("public-plugins") && !lower.startsWith("payload/"),
                        "Unexpected nested member "+name+" / "+item);
                if (!name.equals(SETUP)) continue;
                check(Set.of("META-INF/MANIFEST.MF","dependencies.lock","runtime.tsv","libraries.tsv","server-files.sha256")
                        .contains(item) || item.matches("(ServerSetup|Setup|BridgeLibraries)(\\$[A-Za-z]+)?\\.class"),
                        "Unexpected bootstrap contents "+item);
                if (item.equals("dependencies.lock")) {
                    var lines=text(jar.readAllBytes()).lines().toList();
                    var expected=Files.readAllLines(ROOT.resolve("plugin-bridge/dependencies.lock")).stream()
                            .filter(s->s.startsWith("runtime ")).toList();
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
        if (name.equals(SETUP)) check(entries.containsAll(List.of("ServerSetup.class","META-INF/MANIFEST.MF",
                "dependencies.lock","runtime.tsv","libraries.tsv","server-files.sha256")),"Incomplete server bootstrap");
        if (name.equals(CORE)) check(entries.contains("dev/regionforge/RegionForge.class"),"Core missing");
        if (name.equals(MOD)) check(entries.contains("dev/soil/forge/SoilPlugins.class") &&
                entries.contains("META-INF/mods.toml"),"Forge bridge missing");
        if (name.equals(RUNTIME)) check(entries.contains("dev/soil/runtime/PluginRuntime.class"),"Runtime missing");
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

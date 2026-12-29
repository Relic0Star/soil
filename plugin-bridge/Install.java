import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.*;
import java.util.stream.*;

/** Java 17 installer. Only fixed HTTPS artifacts from the reviewed dependency list. */
public final class Install {
    record Entry(String sha, String name, String url) {}
    static List<Entry> dependencies(InputStream stream, boolean tests) throws Exception {
        if (stream == null) throw new IOException("Missing dependencies.lock");
        var files = new ArrayList<Entry>();
        var names = new HashSet<String>();
        try (var in = new BufferedReader(new InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8))) {
            for (String line : in.lines().toList()) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] a = line.split(" ", -1);
                if (a.length != 4 || !Set.of("runtime","test").contains(a[0]) || !a[1].matches("[0-9a-f]{64}") ||
                    !a[2].matches("[A-Za-z0-9._+-]+\\.jar") || !names.add(a[2]) ||
                    !a[3].startsWith("https://") || !a[3].endsWith("/" + a[2]))
                    throw new IOException("Invalid dependency record");
                if (tests || a[0].equals("runtime")) files.add(new Entry(a[1], a[2], a[3]));
            }
        }
        if (files.isEmpty()) throw new IOException("Empty dependency list");
        return List.copyOf(files);
    }
    static String sha(Path file) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        try (var input = new DigestInputStream(Files.newInputStream(file), hash)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    static Path directory(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) throw new IOException("Symlink directory: " + path);
        Files.createDirectories(path);
        return path;
    }
    private static InputStream download(String url) throws IOException {
        URLConnection c = URI.create(url).toURL().openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(45000);
        c.setRequestProperty("User-Agent","SoilPluginBridge/0.1 (https://github.com/Relic0Star/soil)");
        return c.getInputStream();
    }
    static void verify(Path path, String expected) throws Exception {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !expected.equals(sha(path)))
            throw new IOException("Checksum mismatch, existing file left alone: " + path);
        try (var jar = new JarFile(path.toFile())) {
            if (jar.size() == 0) throw new IOException("Empty archive: " + path);
        }
    }
    static Path resolve(Entry entry, Path folder, Path cache) throws Exception {
        var target = directory(folder).resolve(entry.name);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            verify(target, entry.sha);
            return target;
        }
        Path tmp = Files.createTempFile(folder, ".soil-", ".pending");
        try {
            System.out.println("Checking " + entry.name);
            if (entry.url.startsWith("bundled:")) {
                try (var in = Install.class.getResourceAsStream("/payload/" + entry.name)) {
                    if (in == null) throw new IOException("Missing installer payload " + entry.name);
                    Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                }
            } else if (cache != null) {
                var src = cache.resolve(entry.name);
                verify(src, entry.sha);
                Files.copy(src, tmp, StandardCopyOption.REPLACE_EXISTING);
            } else {
                List<String> urls = new ArrayList<>(List.of(entry.url));
                if (entry.url.startsWith("https://repo.papermc.io/repository/maven-public/")) {
                    String rel = entry.url.substring("https://repo.papermc.io/repository/maven-public/".length());
                    urls.add("https://artifactory.papermc.io/ui/api/v1/download/" +
                            (rel.contains("SNAPSHOT") ? "snapshots/" : "releases/") + rel);
                }
                for (String url : urls) {
                    try (var in = download(url)) {
                        Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                        verify(tmp, entry.sha);
                        break;
                    } catch (IOException e) {
                        if (url.equals(urls.get(urls.size()-1))) throw e;
                    }
                }
            }
            verify(tmp, entry.sha);
            Files.move(tmp, target);
            return target;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
    private static void preflight(Path dir,List<Entry> expected,boolean exclusive) throws Exception {
        var names=new HashSet<String>();
        for (var entry:expected) {
            if (!names.add(entry.name)) throw new IOException("Duplicate file "+entry.name);
            var path=dir.resolve(entry.name);
            if (Files.exists(path,LinkOption.NOFOLLOW_LINKS)) verify(path,entry.sha);
        }
        if (!exclusive) return;
        try (var entries=Files.list(dir)) {
            for (var path:entries.toList()) {
                String name=path.getFileName().toString();
                if (name.toLowerCase(Locale.ROOT).endsWith(".jar") && !names.contains(name))
                    throw new IOException("Unexpected JAR in "+(dir.getFileName().toString().equals("plugins")?"plugins":"soil-libs")+
                            ", move it outside this folder: "+name);
            }
        }
    }
    private static void rejectPermissionConflict(Path mods) throws IOException {
        try (var files=Files.list(mods)) {
            for (var path:files.filter(p->p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")).toList()) {
                if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Cannot inspect mod: "+path);
                try (var jar=new JarFile(path.toFile())) {
                    if (jar.getEntry("net/luckperms/api/LuckPermsProvider.class")!=null) {
                        var meta=jar.getEntry("META-INF/mods.toml");
                        if (meta!=null) try (var in=jar.getInputStream(meta)) {
                            var text=new String(in.readNBytes(1_048_576),java.nio.charset.StandardCharsets.UTF_8);
                            if (text.matches("(?is).*\\bmodId\\s*=\\s*['\"]luckperms['\"].*"))
                                throw new IOException("LuckPerms Forge detected. Install individual plugins without LuckPerms Bukkit.");
                        }
                    }
                }
            }
        }
    }
    private static List<Entry> authMe(Path plugins,List<Entry> preset) throws Exception {
        String base="/META-INF/soil-profiles/";
        var profiles=new Properties();
        try (var in=Install.class.getResourceAsStream(base+"authme.properties")) { profiles.load(in); }
        String selected=null;
        for (var entry:preset) {
            if (profiles.containsKey(entry.sha)) selected=profiles.getProperty(entry.sha);
        }
        if (preset.isEmpty()) try (var jars=Files.list(plugins)) {
            for (var jar:jars.filter(p->p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")).toList()) {
                if (!Files.isRegularFile(jar,LinkOption.NOFOLLOW_LINKS)) continue;
                var profile=profiles.getProperty(sha(jar));
                if (profile==null) continue;
                if (selected!=null) throw new IOException("Install only one AuthMe JAR");
                selected=profile;
            }
        }
        if (selected==null) throw new IOException("Put a supported original AuthMe JAR in plugins/ before using --authme");
        return dependencies(Install.class.getResourceAsStream(base+selected),false);
    }
    public static void main(String[] args) throws Exception {
        String mode=args.length>0 && args[0].startsWith("--") ? args[0] : "";
        if (!Set.of("","--authme","--essentials","--common").contains(mode))
            throw new IllegalArgumentException("Unknown plugin selection");
        boolean auth=mode.equals("--authme") || mode.equals("--common");
        boolean download=mode.equals("--essentials") || mode.equals("--common");
        if (!mode.isEmpty()) args=Arrays.copyOfRange(args,1,args.length);
        if (args.length < 1 || args.length > 2 || Runtime.version().feature()!=17)
            throw new IllegalArgumentException("Java 17: java -jar soil-plugins-installer.jar [--authme|--essentials|--common] <Forge directory> [offline cache]");
        Path root = Path.of(args[0]).toRealPath();
        if (!Files.isDirectory(root.resolve("libraries/net/minecraftforge/forge/1.20.1-47.4.32")))
            throw new IOException("Expected an existing Forge 1.20.1-47.4.32 server");
        Path cache = args.length==2 ? Path.of(args[1]).toRealPath() : null;
        Path lib = directory(root.resolve("soil-libs"));
        Path mods = directory(root.resolve("mods"));
        var plugins=directory(root.resolve("plugins"));
        List<Entry> preset=List.of();
        if (download) {
            rejectPermissionConflict(mods);
            preset=dependencies(Install.class.getResourceAsStream("/public-plugins.lock"),false).stream()
                    .filter(e->auth || (!e.name.startsWith("AuthMe-") && !e.name.startsWith("CMILib"))).toList();
            if (preset.size()!=(auth?8:6)) throw new IOException("Incomplete public plugin list");
            preflight(plugins,preset,true);
        }
        var optional=auth ? authMe(plugins,preset) : List.<Entry>of();
        String[] lines;
        try (var in = Install.class.getResourceAsStream("/payload.sha256")) {
            lines = new String(in.readAllBytes(),java.nio.charset.StandardCharsets.US_ASCII).strip().split("\\n");
        }
        if (lines.length!=2) throw new IOException("Missing payload");
        var bundled = new ArrayList<Entry>();
        for (var line : lines) {
            var fields=line.split(" ");
            if (fields.length!=2 || !fields[1].matches("soil-(runtime|plugins)-[\\w.-]+\\.jar"))
                throw new IOException("Unexpected payload");
            bundled.add(new Entry(fields[0],fields[1],"bundled:"));
        }
        try (var existing=Files.list(mods)) {
            var other=existing.filter(p -> p.getFileName().toString().matches("(?i)soil-plugins-.*\\.jar"))
                .filter(p -> !p.getFileName().toString().equals(bundled.get(1).name)).findFirst();
            if (other.isPresent()) throw new IOException("Remove older bridge before installing: " + other.get());
        }
        var external=dependencies(Install.class.getResourceAsStream("/dependencies.lock"),false);
        var all=new ArrayList<>(external);
        all.add(bundled.get(0));
        preflight(mods,List.of(bundled.get(1)),false);
        preflight(lib,all,true);
        Path authDir=lib.resolve("authme");
        if (auth && Files.exists(authDir,LinkOption.NOFOLLOW_LINKS)) preflight(directory(authDir),optional,true);
        if (cache!=null) {
            for (var entry:preset) if (!Files.exists(plugins.resolve(entry.name),LinkOption.NOFOLLOW_LINKS))
                verify(cache.resolve(entry.name),entry.sha);
            for (var entry:optional) if (!Files.exists(authDir.resolve(entry.name),LinkOption.NOFOLLOW_LINKS))
                verify(cache.resolve(entry.name),entry.sha);
            for (var entry:external) if (!Files.exists(lib.resolve(entry.name),LinkOption.NOFOLLOW_LINKS))
                verify(cache.resolve(entry.name),entry.sha);
        }
        for (var e:external) resolve(e,lib,cache);
        if (auth) {
            directory(authDir);
            for (var e:optional) resolve(e,authDir,cache);
            System.out.println("Verified "+optional.size()+" private AuthMe libraries. AuthMe is now required at startup.");
        }
        for (var entry:preset) resolve(entry,plugins,cache);
        if (!preset.isEmpty()) System.out.println("Verified "+preset.size()+" public plugins. Review plugin configs before opening the server.");
        resolve(bundled.get(0),lib,cache);
        resolve(bundled.get(1),mods,cache);
        System.out.println("Installed Soil Plugin Bridge. Add trusted plugins to plugins/ and restart. EULA and server configuration unchanged.");
    }
}

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.*;
import java.util.stream.*;

/** Java 17 installer. Only fixed HTTPS artifacts from the reviewed dependency list. */
public final class Install extends BridgeLibraries {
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
            if (profiles.containsKey(entry.sha())) selected=profiles.getProperty(entry.sha());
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
                    .filter(e->auth || (!e.name().startsWith("AuthMe-") && !e.name().startsWith("CMILib"))).toList();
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
                .filter(p -> !p.getFileName().toString().equals(bundled.get(1).name())).findFirst();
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
            for (var entry:preset) if (!Files.exists(plugins.resolve(entry.name()),LinkOption.NOFOLLOW_LINKS))
                verify(cache.resolve(entry.name()),entry.sha());
            for (var entry:optional) if (!Files.exists(authDir.resolve(entry.name()),LinkOption.NOFOLLOW_LINKS))
                verify(cache.resolve(entry.name()),entry.sha());
            for (var entry:external) if (!Files.exists(lib.resolve(entry.name()),LinkOption.NOFOLLOW_LINKS))
                verify(cache.resolve(entry.name()),entry.sha());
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

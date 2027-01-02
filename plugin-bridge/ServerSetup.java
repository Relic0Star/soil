import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;

/**
 * No plugin installer or plugin catalog. The empty server keeps the bridge out of
 * Forge's mod list so an unused compatibility layer cannot limit parallel ticks.
 */
public final class ServerSetup extends BridgeLibraries {
    private static final Path LIBS=Path.of("soil-libs"), MODS=Path.of("mods"), PLUGINS=Path.of("plugins");
    private static final Path PARKED=LIBS.resolve("bridge"), AUTH=LIBS.resolve("authme");
    private static boolean exists(Path p) { return Files.exists(p,LinkOption.NOFOLLOW_LINKS); }
    private static void checkDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing or linked directory "+path);
    }
    private static List<Path> jars(Path dir) throws IOException {
        if (!exists(dir)) return List.of();
        checkDirectory(dir);
        try (var stream=Files.list(dir)) {
            var result=stream.filter(p->p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")).toList();
            for (var file:result) if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Expected a regular file: "+file);
            return result;
        }
    }
    private static List<Entry> privateLibraries(Path runtime,List<Path> plugins) throws Exception {
        if (plugins.isEmpty() && !exists(AUTH)) return List.of();
        // Read only the library profiles from our verified runtime. A supported
        // AuthMe JAR must already have been supplied by the server operator.
        try (var jar=new JarFile(runtime.toFile())) {
            String base="META-INF/soil-profiles/";
            var profiles=new Properties();
            try (var in=jar.getInputStream(jar.getJarEntry(base+"authme.properties"))) { profiles.load(in); }
            String selected=null;
            for (var plugin:plugins) {
                String profile=profiles.getProperty(sha(plugin));
                if (profile==null) continue;
                if (selected!=null) throw new IOException("Install only one AuthMe JAR");
                selected=profile;
            }
            if (selected==null) {
                if (exists(AUTH)) throw new IOException("AuthMe is required. Restore the supported original JAR before starting.");
                return List.of();
            }
            return dependencies(jar.getInputStream(jar.getJarEntry(base+selected)),false);
        }
    }
    private static void ensure(Path dir,List<Entry> required,boolean offline) throws Exception {
        for (var entry:required) if (!exists(dir.resolve(entry.name()))) {
            if (offline) throw new IOException("Missing library "+entry.name());
            resolve(entry,dir,null);
        }
    }
    // AuthMe's async cache refresh can race the first login after a SQLite
    // registration. Only seed a new installation of a verified build. Existing
    // directories belong to the operator, even when config.yml is absent.
    private static void initialAuthSettings() throws IOException {
        Path data=PLUGINS.resolve("AuthMe");
        if (exists(data)) return;
        Files.createDirectory(data);
        Files.writeString(data.resolve("config.yml"),"DataSource:\n    caching: false\n",
                StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        System.out.println("[Soil] New AuthMe installation: disabled DataSource.caching for SQLite registration.");
    }
    private static void runtime(boolean offline) throws Exception {
        checkDirectory(LIBS);
        checkDirectory(MODS);
        if (exists(PARKED)) checkDirectory(PARKED);
        var required=dependencies(ServerSetup.class.getResourceAsStream("/dependencies.lock"),false);
        var all=new ArrayList<>(required);
        Path active=null,runtime=null,core=null;
        try (var in=ServerSetup.class.getResourceAsStream("/server-files.sha256")) {
            for (var line:new String(in.readAllBytes(),StandardCharsets.US_ASCII).strip().split("\n")) {
                var parts=line.split(" ");
                if (parts.length!=2 || !parts[0].matches("[0-9a-f]{64}") ||
                        !parts[1].matches("(mods/(regionforge|soil-plugins)|soil-libs/soil-runtime)-[0-9.-]+\\.jar"))
                    throw new IOException("Invalid server file list");
                Path file=Path.of(parts[1]);
                if (parts[1].startsWith("mods/soil-plugins-") && active==null) {
                    active=file;
                    Path parked=PARKED.resolve(active.getFileName());
                    if (exists(parked)) {
                        if (exists(active)) throw new IOException("Duplicate bridge in mods and soil-libs/bridge");
                        file=parked;
                    }
                } else if (parts[1].startsWith("soil-libs/") && runtime==null) {
                    runtime=file;
                    all.add(new Entry(parts[0],file.getFileName().toString(),""));
                } else if (parts[1].startsWith("mods/regionforge-") && core==null) core=file;
                else throw new IOException("Duplicate server file entry");
                verify(file,parts[0]);
            }
        }
        if (core==null || active==null || runtime==null) throw new IOException("Incomplete server file list");
        for (var file:jars(MODS)) if (file.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("soil-plugins-")
                && !file.equals(active)) throw new IOException("Unexpected bridge version "+file);
        if (!offline) directory(PLUGINS);
        var plugins=jars(PLUGINS);
        var auth=privateLibraries(runtime,plugins);
        preflight(LIBS,all,true);
        if (!exists(active) && plugins.isEmpty()) {
            System.out.println("[Soil] Bridge inactive. No plugins or bridge dependencies will be downloaded.");
            return;
        }
        if (!auth.isEmpty()) {
            if (!exists(AUTH) && offline) throw new IOException("Missing private AuthMe libraries");
            if (exists(AUTH)) { checkDirectory(AUTH); preflight(AUTH,auth,true); }
        }
        ensure(LIBS,required,offline);
        if (!auth.isEmpty()) {
            if (!offline) directory(AUTH);
            ensure(AUTH,auth,offline);
            if (!offline) initialAuthSettings();
            System.out.println("[Soil] Verified "+auth.size()+" private AuthMe libraries (SHA-256).");
        }
        // Activate only after all files are verified. Never silently remove the
        // bridge when the last plugin disappears, especially on login servers.
        if (!exists(active)) {
            if (offline) throw new IOException("Bridge not active. Run --install to enable the plugins you supplied.");
            Files.move(PARKED.resolve(active.getFileName()),active);
            System.out.println("[Soil] Enabled bridge for operator-supplied plugins. Review parallel tick settings.");
        }
        System.out.println("[Soil] Verified "+required.size()+" server runtime libraries (SHA-256).");
    }
    public static void main(String[] args) {
        String mode=args.length==1?args[0]:"";
        // Setup verifies Java, handles EULA consent for launches, and rejects unknown options.
        Setup.main(mode.equals("--install") && Setup.installed()?new String[]{"--verify"}:args);
        if (mode.equals("--java17")) return;
        try { runtime(mode.equals("--verify")); }
        catch (Exception e) {
            System.err.println("[Soil] Server setup failed. "+e.getMessage());
            System.exit(1);
        }
    }
}

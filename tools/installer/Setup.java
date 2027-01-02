import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.*;
import java.util.stream.Stream;

/**
 * Bootstrap the original server using the official Forge installer. No game
 * classes or mappings are bundled. Operates relative to the server folder.
 */
public final class Setup {
    static final String VERSION = "1.20.1-47.4.32";
    static final Path CACHE = Path.of(".regionforge"), LIBS = Path.of("libraries");
    static final String FORGE = "net/minecraftforge/forge/" + VERSION + "/";
    static final Path ARGS = LIBS.resolve(FORGE);
    static final Artifact INSTALLER = new Artifact(
            "bb9c8b89d6ec14ada5b9c7bd46c9465f6cda655e6dac5a9dd4ebf0d53d0c88c3", 8879649,
            CACHE.resolve("forge-" + VERSION + "-installer.jar"),
            "https://maven.minecraftforge.net/" + FORGE + "forge-" + VERSION + "-installer.jar");
    static final int PART = 256 * 1024;
    static final Set<String> HOSTS = Set.of("maven.minecraftforge.net", "libraries.minecraft.net", "piston-data.mojang.com");
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    static final String JAVA = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java").toString();
    static final class Network {
        static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(12))
                .version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NORMAL).build();
    }
    record Artifact(String sha, int size, Path file, String url) {
        boolean valid(Path path) throws IOException {
            if (!Files.isRegularFile(path) || Files.size(path) != size) return false;
            MessageDigest digest;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
            try (InputStream in = new DigestInputStream(Files.newInputStream(path), digest)) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            return sha.equals(HexFormat.of().formatHex(digest.digest()));
        }
        void accept(Path tmp) throws IOException {
            if (!valid(tmp)) throw new IOException("SHA-256 or byte count mismatch for " + file);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        String name() { return file.getFileName().toString(); }
    }

    static List<Artifact> readLock(String name) throws IOException {
        var items = new ArrayList<Artifact>();
        try (var r = new BufferedReader(new InputStreamReader(Objects.requireNonNull(Setup.class.getResourceAsStream("/" + name)), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] p = line.split("\t");
                Path out = LIBS.resolve(p[2]).normalize();
                if (!out.startsWith(LIBS) || !p[0].matches("[0-9a-f]{64}")) throw new IOException("Bad lock file");
                items.add(new Artifact(p[0], Integer.parseInt(p[1]), out, p.length == 4 ? p[3] : null));
            }
        }
        return items;
    }

    static byte[] request(Artifact a, int start, int end) throws IOException, InterruptedException {
        URI uri = URI.create(a.url);
        if (!"https".equals(uri.getScheme()) || !HOSTS.contains(uri.getHost())) throw new IOException("Unknown origin");
        var req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(40)).header("User-Agent", "RegionForge-Setup/0.1");
        boolean range = start > 0 || end < a.size;
        if (range) req.header("Range", "bytes=" + start + "-" + (end - 1));
        var res = Network.HTTP.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
        String expected = "bytes " + start + "-" + (end - 1) + "/" + a.size;
        if (res.statusCode() != (range ? 206 : 200) || res.body().length != end - start
                || (range && !expected.equals(res.headers().firstValue("Content-Range").orElse("")))) {
            throw new IOException("HTTP " + res.statusCode() + ", unexpected length or range for " + a.name());
        }
        return res.body();
    }

    static byte[] fetch(Artifact a, int start, int end, int tries) throws IOException, InterruptedException {
        for (int attempt = 1;; attempt++) {
            try { return request(a, start, end); }
            catch (IOException e) {
                if (attempt >= tries) throw new IOException("Download failed: " + a.url + " at byte " + start, e);
                Thread.sleep(attempt * 380L);
            }
        }
    }

    @FunctionalInterface
    interface RangeReader {
        byte[] read(Artifact a, int start, int end, int tries) throws IOException, InterruptedException;
    }

    static void ranges(Artifact a, ExecutorService parts, Path tmp, Path dir, RangeReader read) throws Exception {
        Files.createDirectories(dir);
        List<Path> ordered = new ArrayList<>();
        List<Callable<Void>> calls = new ArrayList<>();
        var failed = new java.util.concurrent.atomic.AtomicReference<IOException>();
        var progress = new AtomicInteger();
        boolean tested = false;
        for (int i = 0; i < a.size; i += PART) {
            final int pos = i, end = Math.min(a.size, i + PART);
            Path file = dir.resolve(Integer.toString(pos));
            ordered.add(file);
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) == end - pos) {
                progress.incrementAndGet();
                continue;
            }
            // Check the first missing range before queuing the rest. Otherwise
            // a rejected TLS handshake can turn into hundreds of retries.
            if (!tested) {
                Files.write(file, read.read(a, pos, end, 2), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                tested = true;
                progress.incrementAndGet();
                continue;
            }
            calls.add(() -> {
                if (failed.get() != null) return null;
                try {
                    Files.write(file, read.read(a, pos, end, 7), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                            StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                } catch (IOException failure) {
                    failed.compareAndSet(null, failure);
                    return null;
                }
                int n = progress.incrementAndGet();
                if (n % 32 == 0) System.out.println("[RegionForge] " + a.name() + " " + n + "/" + ((a.size + PART - 1) / PART));
                return null;
            });
        }
        for (var result : parts.invokeAll(calls)) result.get();
        if (failed.get() != null) throw failed.get();
        try (var out = Files.newOutputStream(tmp)) {
            for (var file : ordered) Files.copy(file, out);
        }
        try { a.accept(tmp); }
        finally {
            // A corrupt piece must never poison subsequent installation attempts.
            for (var file : ordered) Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    static boolean officialObject(String url) {
        return url != null && url.matches("https://piston-data\\.mojang\\.com/v1/objects/[0-9a-f]{40}/server\\.(jar|txt)");
    }

    static Path systemCurl() {
        if (!WINDOWS) return Path.of("/usr/bin/curl");
        String root = System.getenv("SystemRoot");
        if (root == null || !Path.of(root).isAbsolute()) return null;
        return Path.of(root, "System32", "curl.exe");
    }

    static void retryObject(Artifact a, Path tmp, IOException original) throws IOException, InterruptedException {
        if (!officialObject(a.url)) throw original;
        Path curl = systemCurl();
        if (curl == null || !Files.isRegularFile(curl) || !Files.isExecutable(curl)) throw original;
        System.out.println("[RegionForge] Java range request failed. Retrying verified HTTPS download with system curl: " + a.name());
        try {
            // No shell, user curl config, redirect or custom certificate bypass.
            // The expected content and length still come from libraries.tsv.
            int exit = new ProcessBuilder(curl.toString(), "--disable", "--proto", "=https",
                    "--fail", "--silent", "--show-error", "--connect-timeout", "12", "--max-time", "150",
                    "--max-filesize", Integer.toString(a.size), "--output", tmp.toString(), a.url)
                    .redirectError(ProcessBuilder.Redirect.INHERIT).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start().waitFor();
            if (exit != 0) throw new IOException("System curl exit " + exit + " for " + a.name());
            a.accept(tmp);
        } catch (IOException failure) {
            failure.addSuppressed(original);
            throw failure;
        }
    }

    static void download(Artifact a, ExecutorService parts) throws Exception {
        Files.createDirectories(a.file.getParent());
        if (a.valid(a.file)) return;
        Path tmp = Files.createTempFile(a.file.getParent(), "rf-download-", ".tmp");
        try {
            // Prefer a single request. On unstable links resume in small verified ranges.
            if (a.size < 4 * 1024 * 1024 || !a.url.contains("piston-data.mojang.com")) {
                try {
                    Files.write(tmp, fetch(a, 0, a.size, a.size <= PART ? 6 : 2));
                    a.accept(tmp);
                    return;
                } catch (IOException e) {
                    if (a.size <= PART) throw e;
                    System.out.println("[RegionForge] Retrying in ranges: " + a.name());
                }
            }
            var dir = CACHE.resolve("parts").resolve(a.sha);
            try {
                ranges(a, parts, tmp, dir, Setup::fetch);
            } catch (IOException failure) {
                retryObject(a, tmp, failure);
            }
        } finally { Files.deleteIfExists(tmp); }
    }

    static final Path SERVER_MAPPINGS = LIBS.resolve(
            "net/minecraft/server/1.20.1-20230612.114412/server-1.20.1-20230612.114412-mappings.txt");

    static void checkMappings(Artifact mappings) throws IOException {
        if (!mappings.file.equals(SERVER_MAPPINGS) || !Files.isRegularFile(mappings.file, LinkOption.NOFOLLOW_LINKS)
                || !mappings.valid(mappings.file))
            throw new IOException("Missing or incorrect official server mappings: " + SERVER_MAPPINGS);
    }

    // The pinned installer still invokes DOWNLOAD_MOJMAPS with --offline.
    // Its skipIfExists option only checks existence. Verify the lock before
    // enabling it, and again after the child has exited. The temporary
    // class path entry contains one JSON resource, no classes or game data.
    static void writeProfile(Path resource, String original) throws IOException {
        String task = "\"DOWNLOAD_MOJMAPS\",";
        int at = original.indexOf(task);
        if (at < 0 || original.lastIndexOf(task) != at || original.contains("\"--skipIfExists\""))
            throw new IOException("Unexpected Forge server mappings processor");
        int after = at + task.length();
        String profile = original.substring(0, after) + " \"--skipIfExists\"," + original.substring(after);
        try (var output = new JarOutputStream(Files.newOutputStream(resource,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS))) {
            output.putNextEntry(new JarEntry("install_profile.json"));
            output.write(profile.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
    }

    static int runInstaller() throws Exception {
        if (!INSTALLER.valid(INSTALLER.file)) throw new IOException("Forge installer verification failed");
        var mappings = readLock("libraries.tsv").stream().filter(a -> a.file.equals(SERVER_MAPPINGS))
                .findFirst().orElseThrow(() -> new IOException("Server mappings missing from the download lock"));
        checkMappings(mappings);
        String profile;
        try (var jar = new JarFile(INSTALLER.file.toFile());
             var input = jar.getInputStream(Objects.requireNonNull(jar.getJarEntry("install_profile.json")))) {
            profile = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        Path resource = Files.createTempFile(CACHE, "rf-install-profile-", ".jar");
        try {
            writeProfile(resource, profile);
            System.out.println("[RegionForge] Using verified server mappings from the download lock.");
            int exit = new ProcessBuilder(JAVA, "-XX:ActiveProcessorCount=4", "-Xmx1536m",
                    "-cp", resource + File.pathSeparator + INSTALLER.file,
                    "net.minecraftforge.installer.SimpleInstaller", "--offline", "--installServer", ".")
                    .inheritIO().start().waitFor();
            checkMappings(mappings);
            return exit;
        } finally { Files.deleteIfExists(resource); }
    }

    static void install() throws Exception {
        System.out.println("[RegionForge] Installing Forge " + VERSION + " from official sources.");
        System.out.println("[RegionForge] Support Forge: https://files.minecraftforge.net/net/minecraftforge/forge/index_1.20.1.html");
        Files.createDirectories(CACHE);
        var pool = Executors.newFixedThreadPool(5);
        var parts = Executors.newFixedThreadPool(5);
        try {
            download(INSTALLER, parts);
            try (var jar = new JarFile(INSTALLER.file.toFile())) {
                List<Callable<Void>> downloads = new ArrayList<>();
                var counter = new AtomicInteger();
                var items = readLock("libraries.tsv");
                for (Artifact a : items) downloads.add(() -> {
                    if (!a.valid(a.file)) {
                        var entry = jar.getJarEntry("maven/" + LIBS.relativize(a.file).toString().replace('\\', '/'));
                        if (entry == null) download(a, parts);
                        else {
                            Files.createDirectories(a.file.getParent());
                            Path tmp = Files.createTempFile(a.file.getParent(), "rf-embedded-", ".tmp");
                            try (var input = jar.getInputStream(entry)) {
                                Files.copy(input, tmp, StandardCopyOption.REPLACE_EXISTING);
                                a.accept(tmp);
                            } finally { Files.deleteIfExists(tmp); }
                        }
                    }
                    System.out.println("[RegionForge] " + counter.incrementAndGet() + "/" + items.size() + " " + a.name());
                    return null;
                });
                for (var completed : pool.invokeAll(downloads)) completed.get();
            }
        } finally { pool.shutdownNow(); parts.shutdownNow(); }
        System.out.println("[RegionForge] Running the verified Forge installer ...");
        int exit = runInstaller();
        if (exit != 0) throw new IOException("Forge installer exit code " + exit);
        verify();
    }

    static boolean installed() {
        return Files.isRegularFile(ARGS.resolve("win_args.txt")) && Files.isRegularFile(ARGS.resolve("unix_args.txt"))
                && Files.isRegularFile(ARGS.resolve("forge-" + VERSION + "-server.jar"));
    }
    static void verify() throws IOException {
        if (!installed()) throw new IOException("Expected Forge " + VERSION + ". Use --install in this server directory.");
        var jars = readLock("runtime.tsv");
        List<String> invalid = new ArrayList<>();
        for (Artifact a : jars) if (!a.valid(a.file)) invalid.add(a.file.toString());
        if (!invalid.isEmpty()) throw new IOException("Missing or modified installed files: " + String.join(", ", invalid));
        System.out.println("[RegionForge] Verified " + jars.size() + " Forge installation JARs (SHA-256).");
    }

    public static void main(String[] args) {
        if (Runtime.version().feature() != 17) {
            System.err.println("[RegionForge] Use Java 17.");
            System.exit(2);
        }
        try {
            String mode = args.length == 0 ? "" : args[0];
            if (args.length > 1) throw new IllegalArgumentException("Expected at most one argument");
            switch (mode) {
                case "--java17" -> { return; }
                case "--install" -> { install(); return; }
                case "--verify" -> { verify(); return; }
                case "", "--forge-only" -> { }
                default -> throw new IllegalArgumentException("Options: --install, --verify or --forge-only");
            }
            Properties eula = new Properties();
            Path agreement = Path.of("eula.txt");
            if (Files.isRegularFile(agreement)) try (var r = Files.newBufferedReader(agreement)) { eula.load(r); }
            if (!"true".equalsIgnoreCase(eula.getProperty("eula"))) {
                System.err.println("[RegionForge] Read https://aka.ms/MinecraftEULA");
                System.err.println("If you agree, set eula=true in eula.txt and start again.");
                System.err.println("请先阅读 Minecraft EULA。同意后请将 eula.txt 中的 eula=false 改为 eula=true，再重新启动。");
                System.exit(3);
            }
            if (!installed()) install();
            else verify();
        } catch (Exception e) {
            System.err.println("[RegionForge] Setup failed. Check the network, disk space and Java 17. Re-run to retry.");
            e.printStackTrace(System.err);
            System.exit(1);
        }
    }
}

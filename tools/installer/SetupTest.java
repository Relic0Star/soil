import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.jar.JarFile;

/** Offline checks. No Forge binaries or real installation are required. */
public final class SetupTest {
    private static final String ARGS = "[\"--task\",\"DOWNLOAD_MOJMAPS\",\"--output\",\"{MOJMAPS}\"]";
    private static void reject(Path target, String source) throws Exception {
        try {
            Setup.writeProfile(target, source);
            throw new AssertionError("Expected a rejected install profile");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("Unexpected Forge")) throw expected;
        }
    }

    static void checkRanges() throws Exception {
        var dir = Files.createTempDirectory("soil range tests ");
        var cache = dir.resolve("parts");
        var tmp = dir.resolve("temp");
        var target = dir.resolve("expected");
        var workers = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var data = new byte[Setup.PART * 3 + 13];
            new java.util.Random(1).nextBytes(data);
            var sha = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(data));
            String url = "https://piston-data.mojang.com/v1/objects/" + "0".repeat(40) + "/server.jar";
            var entry = new Setup.Artifact(sha, data.length, target, url);
            if (!Setup.officialObject(url) || !Setup.officialObject(url.replace(".jar", ".txt")))
                throw new AssertionError("Expected official endpoint");
            for (var bad : java.util.List.of(url.replace("https:", "http:"), url + "?x",
                    url.replace(".com/", ".com.invalid/"), url.replace("server.jar", "test.jar"), url + "/"))
                if (Setup.officialObject(bad)) throw new AssertionError("Unexpected fallback URL");
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            for (int limit : new int[]{1, 2}) {
                calls.set(0);
                try {
                    Setup.ranges(entry, workers, tmp, cache, (a, start, end, tries) -> {
                        if (calls.incrementAndGet() == limit) throw new IOException("simulated");
                        return java.util.Arrays.copyOfRange(data, start, end);
                    });
                    throw new AssertionError("Failed request must stop the transfer");
                } catch (IOException expected) {
                    if (!"simulated".equals(expected.getMessage()) || calls.get() != limit || Files.exists(target))
                        throw new AssertionError("Unexpected retry after a failed transfer", expected);
                }
            }
            calls.set(0);
            Setup.ranges(entry, workers, tmp, cache, (a, start, end, tries) -> {
                calls.incrementAndGet();
                if (start == 0) throw new AssertionError("First verified-length range should be reused");
                return java.util.Arrays.copyOfRange(data, start, end);
            });
            if (calls.get() != 3 || !entry.valid(target) || Files.exists(cache))
                throw new AssertionError("Failure resuming the interrupted download");
            Files.delete(target);
            try {
                Setup.ranges(entry, workers, tmp, cache, (a, start, end, tries) -> new byte[end - start]);
                throw new AssertionError("Invalid complete artifact accepted");
            } catch (IOException expected) {
                if (!expected.getMessage().contains("SHA-256") || Files.exists(target) || Files.exists(cache))
                    throw new AssertionError("Damaged parts should not survive", expected);
            }
        } finally {
            workers.shutdownNow();
            Files.deleteIfExists(target);
            Files.deleteIfExists(tmp);
            for (int i = 0; i < 4; i++) Files.deleteIfExists(cache.resolve(Integer.toString(i * Setup.PART)));
            Files.deleteIfExists(cache);
            Files.deleteIfExists(dir);
        }
    }

    public static void main(String[] args) throws Exception {
        checkRanges();
        var locked = Setup.readLock("libraries.tsv").stream()
                .filter(a -> a.file().equals(Setup.SERVER_MAPPINGS)).toList();
        if (locked.size() != 1 || locked.get(0).size() != 6154195 ||
                !locked.get(0).sha().equals("dca153d20defb32cfac3f069c3bf77b3e13c30ae63847637479d3137e099bb72"))
            throw new AssertionError("Unexpected mapping lock");
        Path out = Files.createTempFile("soil setup check ", ".jar");
        try {
            String source = "{\"processors\":[{\"args\":" + ARGS + "},{\"args\":[\"{MOJMAPS}\"]}]}";
            Setup.writeProfile(out, source);
            byte[] once = Files.readAllBytes(out);
            try (var jar = new JarFile(out.toFile())) {
                if (jar.size() != 1) throw new AssertionError("Only an install profile is allowed");
                try (var in = jar.getInputStream(jar.getJarEntry("install_profile.json"))) {
                    String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    if (!text.equals(source.replace("\"--output\"", " \"--skipIfExists\",\"--output\"")))
                        throw new AssertionError("Only the mapping download should change");
                }
            }
            reject(out, "{}");
            reject(out, source + source);
            reject(out, source.replace("\"--output\"", "\"--skipIfExists\",\"--output\""));
            if (!java.util.Arrays.equals(once, Files.readAllBytes(out)))
                throw new AssertionError("Unexpected profiles must leave existing files alone");
            var mappings = locked.get(0);
            if (mappings.valid(out)) throw new AssertionError("Unexpected mapping content accepted");
            var wrong = new Setup.Artifact("0".repeat(64), once.length, out, null);
            if (wrong.valid(out)) throw new AssertionError("Invalid same-size file accepted");
            try {
                Setup.checkMappings(wrong);
                throw new AssertionError("Unrelated file accepted for the mapping processor");
            } catch (IOException expected) {
                if (!expected.getMessage().contains("server mappings")) throw expected;
            }
        } finally { Files.deleteIfExists(out); }
        System.out.println("PASS installation profile, mapping lock, partial transfers, resume and verification failures");
    }
}

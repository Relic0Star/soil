import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Standalone checks using the project's existing core and test-only Forge probe. */
public final class ForgeInventoryTest {
    private static int checks;
    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        checks++;
    }
    private static String report(int expected, Path... files) {
        var bytes = new ByteArrayOutputStream();
        try (var output = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            check(ForgeInventory.report(List.of(files), output) == expected, "scan exit");
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }
    private static byte[] fixture(String... rows) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(bytes)) {
            for (int i = 0; i < rows.length; i += 2) {
                out.putNextEntry(new ZipEntry(rows[i]));
                out.write(rows[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
    private static void refused(String json) {
        try {
            ForgeInventory.declaredPaths(json);
            throw new AssertionError("Bad or ambiguous declaration accepted");
        } catch (IllegalArgumentException expected) { checks++; }
    }
    private static void limited(byte[] body, ForgeInventory.Budget budget) {
        try {
            ForgeInventory.nested(new ByteArrayInputStream(body), budget);
            throw new AssertionError("Limit not enforced");
        } catch (IOException expected) { checks++; }
    }

    private static void jarJar(String probeToml) throws IOException {
        String path = "META-INF/jarjar/probe.jar";
        String item = "{\"path\":\"" + path + "\",\"identifier\":{\"path\":\"ignored\"}}";
        String good = "{\"jars\":[" + item + "],\"note\":\"unlisted.jar\"}";
        check(ForgeInventory.declaredPaths(good).equals(List.of(path)), "only direct declarations");
        check(ForgeInventory.declaredPaths(good.replace("/", "\\/")).equals(List.of(path)), "escaped slash");
        check(ForgeInventory.declaredPaths("{\"jars\":[]} \n").isEmpty(), "empty JarJar list");
        refused(good.replace("probe.jar", "../probe.jar"));
        refused(good.replace("META-INF/jarjar/", "lib/"));
        refused(good.replace("\"path\":\"META", "\"path\":\"other\",\"path\":\"META"));
        refused(good + "extra");
        refused("{\"jars\":[" + item + "," + item + "]}");
        refused("{\"jars\":[{\"identifier\":{\"path\":\"" + path + "\"}}]}");
        refused("{\"jars\":[" + String.join(",", Collections.nCopies(33, item)) + "]}");
        refused("{\"jars\":[]," + "\"x\":" + "[".repeat(17) + "]".repeat(17) + "}");

        byte[] body = fixture("META-INF/jarjar/metadata.json", good, "META-INF/mods.toml", probeToml);
        var budget = new ForgeInventory.Budget();
        var inner = ForgeInventory.nested(new ByteArrayInputStream(body), budget);
        check(inner.mods().equals(Map.of("regionforgeprobe", "1.0.0")), "nested mod ID from TOML");
        check(inner.nested().isEmpty() && inner.hints().contains("jarjar:deeper-metadata"), "no second level");
        check(budget.entries == 8190 && budget.bytes == 32 * 1024 * 1024 - body.length, "charge archive and entries");
        budget.entries = 1;
        limited(body, budget);
        budget = new ForgeInventory.Budget();
        budget.bytes = body.length - 1;
        limited(body, budget);
        budget = new ForgeInventory.Budget();
        budget.expanded = 2;
        limited(body, budget); // an ignored entry must consume the expanded-byte budget too
        budget = new ForgeInventory.Budget();
        budget.metadata = 2;
        limited(body, budget);
        budget = new ForgeInventory.Budget();
        budget.archives = 1;
        ForgeInventory.nested(new ByteArrayInputStream(body), budget);
        limited(body, budget);
        limited(fixture("META-INF/mods.toml", "x".repeat(1024 * 1024 + 1)), new ForgeInventory.Budget());
        limited(new byte[]{1, 2, 3}, new ForgeInventory.Budget());
        check(ForgeInventory.nested(new ByteArrayInputStream(fixture("lib.txt", "no mods")),
            new ForgeInventory.Budget()).mods().isEmpty(), "library is not a mod");
    }

    private static void create(Path file) {
        String result = report(0, file);
        check(result.contains("mods={create=6.0.8}"), "Create fixture");
        check(result.contains("jarjar:declared=4"), "all four JarJar declarations");
        check(result.contains("jarjar:without-mod-id=1"), "Registrate has no Forge mod ID");
        check(result.contains("jarjar:deeper-metadata"), "deeper declarations are flagged, never followed");
        check(result.contains("nestedCandidates={flywheel=[1.0.5], mixinextras=[0.4.1], ponder=[1.0.91]}"),
              "embedded Flywheel, MixinExtras and Ponder candidates");
        check(result.contains("requiredWithNestedCandidate=[ponder] requiredNotSeen=[]"),
              "server-side Ponder required, client-only Flywheel not required");
        check(result.contains("jars=1 ids=1 unreadable=0 duplicateIds=[]"), "nested mods are not top-level IDs");
        check(!result.contains("jarjar:unreadable") && !result.contains("jarjar:limit-reached"),
              "all declared entries were readable within budget");
        String repeated = report(0, file, file);
        check(repeated.contains("duplicateIds=[create]"), "repeated nested candidates are not duplicate IDs");
        System.out.println(result.strip());
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 1 || args.length > 2) throw new IllegalArgumentException("Expected project root [Create 6.0.8 JAR]");
        Path root = Path.of(args[0]);
        Path core = root.resolve("build/regionforge-1.20.1-0.5.9.jar");
        Path probe = root.resolve("build/regionforgeprobe.jar");
        Path metadata = root.resolve("test/fixture/resources/META-INF/mods.toml");
        String together = report(0, core, probe);
        check(together.contains("mods={regionforge=0.5.9}"), "core version from TOML");
        check(together.contains("mixin:regionforge.mixins.json"), "manifest mixin and resource");
        check(together.contains("mixin-resources:1"), "mixin resource count");
        check(together.contains("mods={regionforgeprobe=1.0.0} requires=[regionforge]"), "probe dependency");
        check(together.contains("ids=2 unreadable=0 duplicateIds=[] requiredWithNestedCandidate=[] requiredNotSeen=[]"), "complete set");
        check(!together.contains(root.toAbsolutePath().toString()), "no private paths");
        check(report(0, probe).contains("requiredNotSeen=[regionforge]"), "missing core");
        check(report(0, probe, probe).contains("duplicateIds=[regionforgeprobe]"), "repeated ID");
        check(report(1, metadata, core).contains("jars=2 ids=1 unreadable=1"), "bad file isolated");
        check(report(0).contains("jars=0 ids=0"), "empty list");

        var info = new ForgeInventory.Info();
        String source = Files.readString(metadata);
        ForgeInventory.parse(info, source.replace("'''Runs only", "'''\n[[mods]]\nmodId=\"ignored\"\nRuns only")
            .replace("side=\"SERVER\"", "side=\"CLIENT\""));
        check(info.mods().keySet().equals(Set.of("regionforgeprobe")), "description is not a declaration");
        check(info.required().isEmpty(), "client-only dependency does not block a server");
        jarJar(source);
        if (args.length == 2) create(Path.of(args[1]));
        System.out.println("PASS " + checks + " read-only Forge inventory checks");
    }
}

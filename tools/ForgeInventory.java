import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.zip.*;

/**
 * Read-only Forge 1.20.1 inventory. Never loads classes or extracts archives.
 * Hints are not a replacement for the Forge loader or RegionForge guards.
 * Only top-level server requirements are reported. A matching declared nested
 * ID is a candidate, regardless of version. No dependency graph is resolved.
 * Run with JDK 17: java tools/ForgeInventory.java <mods-directory>
 */
public final class ForgeInventory {
    private static final int LIMIT = 1024 * 1024;
    private static final Set<String> BUILTINS = Set.of("forge", "minecraft");
    private static final Pattern HEADER = Pattern.compile(
        "\\[\\[\\s*(mods|dependencies\\s*\\.\\s*[a-z0-9_]+)\\s*]]\\s*(?:#.*)?");
    private static final Pattern VALUE = Pattern.compile(
        "(modId|mandatory|side|version)\\s*=\\s*(?:\"([^\"\\\\]*)\"|'([^']*)'|(true|false))\\s*(?:#.*)?");
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_]{1,63}");

    record Info(SortedMap<String,String> mods, SortedSet<String> required,
                SortedSet<String> hints, SortedMap<String,SortedSet<String>> nested) {
        Info() { this(new TreeMap<>(), new TreeSet<>(), new TreeSet<>(), new TreeMap<>()); }
    }

    // Limit both declared and actual decompressed size, including the manifest.
    private static byte[] read(ZipFile jar, String name) throws IOException {
        ZipEntry entry = jar.getEntry(name);
        if (entry == null) return null;
        if (entry.getSize() > LIMIT) throw new IOException("Metadata too large");
        try (InputStream input = jar.getInputStream(entry)) {
            byte[] bytes = input.readNBytes(LIMIT + 1);
            if (bytes.length > LIMIT) throw new IOException("Metadata too large");
            return bytes;
        }
    }

    private static void finish(Info info, String section, Map<String,String> fields) {
        if (section == null) return;
        String id = fields.getOrDefault("modId", "");
        if (!ID.matcher(id).matches()) {
            info.hints.add("unresolved-id");
        } else if (section.equals("mods")) {
            if (info.mods.putIfAbsent(id, fields.getOrDefault("version", "?")) != null)
                info.hints.add("repeated-declaration:" + id);
        } else if ("true".equals(fields.get("mandatory")) && !"CLIENT".equals(fields.get("side"))) {
            info.required.add(id);
        }
    }

    // Recognize common literal fields only. Never interpret free-form descriptions
    // or dependencies as mod declarations. Forge resolves placeholders and ranges.
    static void parse(Info info, String text) {
        String section = null, quote = null;
        var fields = new HashMap<String,String>();
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (quote != null) {
                if (line.contains(quote)) quote = null;
                continue;
            }
            if (line.startsWith("#") || line.isEmpty()) continue;
            int eq = line.indexOf('=');
            if (eq > 0) {
                String value = line.substring(eq + 1).stripLeading();
                if (value.startsWith("'''") || value.startsWith("\"\"\"")) {
                    String token = value.substring(0, 3);
                    if (!value.substring(3).contains(token)) quote = token;
                    continue;
                }
            }
            if (line.startsWith("[")) {
                finish(info, section, fields);
                fields.clear();
                var header = HEADER.matcher(line);
                section = header.matches() ? header.group(1) : null;
                continue;
            }
            if (section == null) continue;
            var value = VALUE.matcher(line);
            if (!value.matches()) continue;
            String field = value.group(1);
            for (int i = 2; i <= 4; i++) if (value.group(i) != null) fields.put(field, value.group(i));
        }
        finish(info, section, fields);
        if (quote != null || info.mods.isEmpty()) info.hints.add("incomplete-metadata");
    }

    private static final String JARJAR = "META-INF/jarjar/metadata.json";
    private static final String MODS = "META-INF/mods.toml";
    private static final int MAX_NESTED = 32, MAX_JAR_BYTES = 8 * LIMIT;

    // A bounded JSON reader for JarJar. Do not infer mod IDs from Maven
    // artifact names, text fragments or unreferenced .jar resources.
    private static final class Json {
        final String text;
        int at, tokens;
        Json(String text) { this.text = text; }
        private static void require(boolean valid) {
            if (!valid) throw new IllegalArgumentException("Invalid JarJar metadata");
        }
        private void space() {
            while (at < text.length() && " \r\n\t".indexOf(text.charAt(at)) >= 0) at++;
        }
        private boolean eat(char c) {
            space();
            if (at >= text.length() || text.charAt(at) != c) return false;
            at++;
            return true;
        }
        private String string() {
            require(eat('"'));
            var result = new StringBuilder();
            while (at < text.length()) {
                char c = text.charAt(at++);
                if (c == '"') return result.toString();
                require(c >= 32);
                if (c == '\\') {
                    require(at < text.length());
                    char escape = text.charAt(at++);
                    if (escape == 'u') {
                        require(at + 4 <= text.length());
                        int value = 0;
                        for (int i = 0; i < 4; i++) {
                            int digit = Character.digit(text.charAt(at++), 16);
                            require(digit >= 0);
                            value = 16 * value + digit;
                        }
                        c = (char) value;
                    } else {
                        int index = "\"\\/bfnrt".indexOf(escape);
                        require(index >= 0);
                        c = "\"\\/\b\f\n\r\t".charAt(index);
                    }
                }
                result.append(c);
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }
        private Object value(int depth) {
            require(depth <= 16 && ++tokens <= 4096);
            if (eat('{')) {
                var map = new HashMap<String,Object>();
                if (!eat('}')) {
                    do {
                        String key = string();
                        require(eat(':') && !map.containsKey(key));
                        map.put(key, value(depth + 1));
                    } while (eat(','));
                    require(eat('}'));
                }
                return map;
            }
            if (eat('[')) {
                var list = new ArrayList<>();
                if (!eat(']')) {
                    do { list.add(value(depth + 1)); } while (eat(','));
                    require(eat(']'));
                }
                return list;
            }
            require(at < text.length());
            if (text.charAt(at) == '"') return string();
            int start = at;
            while (at < text.length() && ",]} \t\r\n".indexOf(text.charAt(at)) < 0) at++;
            require(at - start <= 128 && text.substring(start, at).matches(
                "true|false|null|-?(0|[1-9][0-9]*)(\\.[0-9]+)?([Ee][+-]?[0-9]+)?"));
            return Boolean.FALSE; // literals are irrelevant to this projection
        }
    }

    static List<String> declaredPaths(String text) {
        var reader = new Json(text);
        Object root = reader.value(0);
        reader.space();
        if (reader.at != text.length() || !(root instanceof Map<?,?> obj)
                || !(obj.get("jars") instanceof List<?> jars) || jars.size() > MAX_NESTED)
            throw new IllegalArgumentException("Invalid JarJar list");
        var paths = new LinkedHashSet<String>();
        for (Object item : jars) {
            if (!(item instanceof Map<?,?> entry) || !(entry.get("path") instanceof String path)
                    || !path.startsWith("META-INF/jarjar/") || !path.endsWith(".jar")
                    || path.length() > 512 || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0
                    || path.chars().anyMatch(Character::isISOControl)
                    || Arrays.stream(path.split("/")).anyMatch(p -> p.isEmpty() || p.equals(".") || p.equals(".."))
                    || !paths.add(path))
                throw new IllegalArgumentException("Invalid JarJar path");
        }
        return List.copyOf(paths);
    }

    // All nested limits are shared across one top-level JAR. The stream must
    // charge irrelevant entries too, instead of allowing closeEntry to drain
    // arbitrary data. Nothing from a second nesting level is opened.
    static final class Budget {
        int archives = MAX_NESTED, entries = 8192, bytes = 32 * LIMIT, expanded = 64 * LIMIT;
        int metadata = 2 * LIMIT;
    }
    private static final class Limit extends IOException {
        private static final long serialVersionUID = 1L;
    }
    static Info nested(InputStream source, Budget budget) throws IOException {
        if (budget.archives-- <= 0 || budget.entries <= 0 || budget.bytes <= 0 || budget.expanded <= 0)
            throw new Limit();
        int max = Math.min(MAX_JAR_BYTES, budget.bytes);
        byte[] bytes = source.readNBytes(max + 1);
        if (bytes.length > max) throw new Limit();
        budget.bytes -= bytes.length;
        var info = new Info();
        byte[] toml = null, buffer = new byte[8192];
        try (var jar = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            int count = 0;
            for (ZipEntry entry; (entry = jar.getNextEntry()) != null;) {
                if (--budget.entries < 0) throw new Limit();
                count++;
                if (JARJAR.equals(entry.getName())) info.hints.add("jarjar:deeper-metadata");
                boolean metadata = MODS.equals(entry.getName());
                if (metadata && toml != null) throw new ZipException("Repeated mod metadata");
                var out = metadata ? new ByteArrayOutputStream() : null;
                for (int n; (n = jar.read(buffer, 0, Math.min(buffer.length, budget.expanded + 1))) >= 0;) {
                    if ((budget.expanded -= n) < 0) throw new Limit();
                    if (metadata) {
                        if ((budget.metadata -= n) < 0 || out.size() + n > LIMIT) throw new Limit();
                        out.write(buffer, 0, n);
                    }
                }
                if (metadata) toml = out.toByteArray();
            }
            if (count == 0) throw new ZipException("No nested entries");
        }
        if (toml != null) parse(info, utf8(toml));
        return info;
    }

    private static String utf8(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }
    private static void jarJar(ZipFile jar, Info info) {
        var budget = new Budget();
        try {
            byte[] metadata = read(jar, JARJAR);
            if (metadata == null) return;
            var paths = declaredPaths(utf8(metadata));
            info.hints.add("jarjar:declared=" + paths.size());
            int libraries = 0;
            for (String path : paths) {
                var entry = jar.getEntry(path);
                if (entry == null || entry.isDirectory()) { info.hints.add("jarjar:missing-entry"); continue; }
                if (entry.getSize() < 0 || entry.getSize() > Math.min(MAX_JAR_BYTES, budget.bytes)) throw new Limit();
                try (var stream = jar.getInputStream(entry)) {
                    Info child = nested(stream, budget);
                    if (child.mods.isEmpty()) libraries++;
                    if (child.hints.contains("jarjar:deeper-metadata")) info.hints.add("jarjar:deeper-metadata");
                    if (child.hints.contains("incomplete-metadata")) info.hints.add("jarjar:incomplete-metadata");
                    if (child.mods.size() + info.nested.size() > 512) throw new Limit();
                    child.mods.forEach((id, version) ->
                        info.nested.computeIfAbsent(id, key -> new TreeSet<>()).add(version));
                } catch (Limit limit) {
                    throw limit;
                } catch (IOException | IllegalArgumentException broken) {
                    info.hints.add("jarjar:unreadable-entry");
                }
            }
            if (libraries > 0) info.hints.add("jarjar:without-mod-id=" + libraries);
        } catch (Limit limit) {
            info.hints.add("jarjar:limit-reached");
        } catch (IOException | IllegalArgumentException invalid) {
            info.hints.add("jarjar:unreadable-metadata");
        }
    }

    private static Info inspect(Path path) throws IOException {
        var info = new Info();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected a regular file");
        try (var jar = new ZipFile(path.toFile())) {
            byte[] toml = read(jar, MODS);
            if (toml == null) info.hints.add("no-forge-toml");
            else parse(info, utf8(toml));
            byte[] manifest = read(jar, "META-INF/MANIFEST.MF");
            if (manifest != null) {
                var attrs = new Manifest(new ByteArrayInputStream(manifest)).getMainAttributes();
                String declared = attrs.getValue("MixinConfigs");
                if (declared != null) for (String raw : declared.split(",")) {
                    String config = raw.strip();
                    if (config.isEmpty()) continue;
                    info.hints.add((jar.getEntry(config) == null ? "missing-mixin:" : "mixin:") + config);
                }
                String version = attrs.getValue("Implementation-Version");
                if (version != null) info.mods.replaceAll((key, v) -> v.equals("${file.jarVersion}") ? version : v);
            }
            jarJar(jar, info);
            // A resource is only a candidate. Its presence does not prove application.
            long resources = jar.stream().map(ZipEntry::getName)
                .filter(n -> n.endsWith(".json") && (n.endsWith(".mixins.json") || n.startsWith("mixins.")))
                .count();
            if (resources > 0) info.hints.add("mixin-resources:" + resources);
            if (jar.getEntry("META-INF/accesstransformer.cfg") != null) info.hints.add("access-transformer");
            if (jar.getEntry("META-INF/coremods.json") != null) info.hints.add("coremods");
            if (jar.getEntry("fabric.mod.json") != null) info.hints.add("fabric-metadata");
            if (jar.getEntry("META-INF/neoforge.mods.toml") != null) info.hints.add("neoforge-metadata");
        }
        return info;
    }

    // Print basenames only. Unknown or unreadable inputs never grant trust.
    private static String printable(Object value) {
        String text = String.valueOf(value);
        if (text.length() > 2048) text = text.substring(0, 2048) + "...";
        return text.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "?");
    }

    static int inventory(Path folder, PrintStream out) throws IOException {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected a directory");
        List<Path> files;
        try (var listing = Files.list(folder)) {
            files = listing.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                           .sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
        }
        return report(files, out);
    }

    static int report(List<Path> files, PrintStream out) {
        var seen = new TreeMap<String,Integer>();
        var required = new TreeSet<String>();
        var nested = new TreeSet<String>();
        int unreadable = 0;
        for (Path file : files) {
            String name = printable(file.getFileName());
            try {
                Info info = inspect(file);
                info.mods.keySet().forEach(id -> seen.merge(id, 1, Integer::sum));
                required.addAll(info.required);
                nested.addAll(info.nested.keySet());
                out.println(name + " mods=" + printable(info.mods) + " requires=" + info.required
                            + " hints=" + printable(info.hints)
                            + (info.nested.isEmpty() ? "" : " nestedCandidates=" + printable(info.nested)));
            } catch (IOException | IllegalArgumentException e) {
                unreadable++;
                out.println(name + " unreadable=" + e.getClass().getSimpleName());
            }
        }
        required.removeAll(BUILTINS);
        required.removeAll(seen.keySet());
        var candidates = new TreeSet<>(required);
        candidates.retainAll(nested);
        required.removeAll(candidates);
        var duplicates = seen.entrySet().stream().filter(e -> e.getValue() > 1).map(Map.Entry::getKey).toList();
        out.println("jars=" + files.size() + " ids=" + seen.size() + " unreadable=" + unreadable
                    + " duplicateIds=" + duplicates + " requiredWithNestedCandidate=" + candidates
                    + " requiredNotSeen=" + required);
        out.println("Advisory only. Nested candidates come from one declared JarJar level."
                    + " Forge resolves versions and dependencies. Check regionforge compat after startup.");
        return unreadable == 0 ? 0 : 1;
    }

    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("Usage: java tools/ForgeInventory.java <mods-directory>");
            System.exit(2);
        }
        try {
            int code = inventory(Path.of(args[0]), System.out);
            if (code != 0) System.exit(code);
        } catch (IOException | UncheckedIOException | InvalidPathException ex) {
            System.err.println("Cannot inspect directory (" + ex.getClass().getSimpleName() + ")");
            System.exit(2);
        }
    }
}

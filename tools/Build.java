import javax.tools.ToolProvider;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.jar.*;
import java.util.stream.*;

/**
 * Offline, Java 17-only build. Uses the official Forge server installation for
 * both dependencies and mappings. No Gradle daemon, client, or user caches.
 */
class Build {
    static final String VERSION = "1.20.1-47.4.32";
    static final String MCP = "1.20.1-20230612.114412";
    static final String RELEASE = "regionforge-1.20.1-0.5.9";
    static final Path BUILD = Path.of("build").toAbsolutePath().normalize();
    static final Path JAVA = Path.of(System.getProperty("java.home"), "bin", "java");
    static final Path GAME = BUILD.resolve("local-named.jar");
    static final Path MAP = BUILD.resolve("srg-to-official.tsrg");
    static Path libs, forge, patched, universal, srg, renamer, srgUtils;

    // Forge rejects an empty Maven range during mod discovery. Check the
    // actual test JAR before launching any of the integration servers.
    static void checkProbe(Path file) throws IOException {
        String v = RELEASE.substring(RELEASE.lastIndexOf('-')+1);
        String[] parts = v.split("\\.");
        String end = parts[0]+"."+(Integer.parseInt(parts[1])+1)+".0";
        String required = "versionRange=\"["+v+","+end+")\"";
        try (var jar = new JarFile(file.toFile())) {
            var manifest = jar.getManifest();
            if (manifest == null || !"regionforgeprobe.mixins.json".equals(manifest.getMainAttributes().getValue("MixinConfigs"))
                    || jar.getEntry("regionforgeprobe.mixins.json") == null
                    || jar.getEntry("dev/regionforgeprobe/mixin/MergeProbeMixin.class") == null)
                throw new IOException("Missing integration merge observer");
            var entry = jar.getEntry("META-INF/mods.toml");
            if (entry == null) throw new IOException("Missing integration probe metadata");
            try (var in = new BufferedReader(new InputStreamReader(jar.getInputStream(entry), java.nio.charset.StandardCharsets.UTF_8))) {
                boolean dependency = false;
                for (String line; (line = in.readLine()) != null;) {
                    line = line.trim();
                    if (line.startsWith("[")) dependency = false;
                    if (line.equals("modId=\"regionforge\"")) dependency = true;
                    if (dependency && line.equals(required)) return;
                }
            }
        }
        throw new IOException("Unexpected RegionForge test dependency. Expected "+required);
    }

    static Path require(Path p) {
        if (!Files.isRegularFile(p)) throw new IllegalArgumentException("Missing file: " + p);
        return p;
    }
    static void tool(String name, String... args) throws Exception {
        var command = new ArrayList<>(List.of(JAVA.toString(), "-Xmx1350m", "-XX:ActiveProcessorCount=4"));
        Collections.addAll(command, args);
        var log = BUILD.resolve(name + ".log");
        System.out.println("  " + name);
        var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (process.waitFor() != 0) {
            var lines = Files.readAllLines(log);
            lines.stream().skip(Math.max(0, lines.size()-40)).forEach(System.err::println);
            throw new IOException(name + " failed, see " + log);
        }
    }
    static List<Path> files(Path dir, String extension) throws Exception {
        try (var paths = Files.walk(dir)) {
            // Path ordering is platform-specific. Sort by the case-sensitive JAR entry name instead.
            return paths.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(extension))
                    .sorted(Comparator.comparing(p -> dir.relativize(p).toString().replace('\\','/'))).toList();
        }
    }
    static String cp(Collection<Path> paths) {
        return paths.stream().map(Path::toString).collect(Collectors.joining(File.pathSeparator));
    }
    static void clear(Path dir) throws IOException {
        if (!dir.getParent().equals(BUILD) || Files.isSymbolicLink(dir)) throw new IOException("Invalid output path");
        if (Files.exists(dir)) Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path p, BasicFileAttributes a) throws IOException {
                Files.delete(p);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path p, IOException ex) throws IOException {
                if (ex != null) throw ex;
                Files.delete(p);
                return FileVisitResult.CONTINUE;
            }
        });
        Files.createDirectories(dir);
    }
    static void setup(Path server) throws Exception {
        libs = server.toAbsolutePath().normalize().resolve("libraries");
        forge = libs.resolve("net/minecraftforge/forge/" + VERSION);
        patched = require(forge.resolve("forge-" + VERSION + "-server.jar"));
        universal = require(forge.resolve("forge-" + VERSION + "-universal.jar"));
        var mc = libs.resolve("net/minecraft/server/" + MCP);
        srg = require(mc.resolve("server-" + MCP + "-srg.jar"));
        renamer = require(libs.resolve("net/minecraftforge/ForgeAutoRenamingTool/0.1.22/ForgeAutoRenamingTool-0.1.22-all.jar"));
        srgUtils = require(libs.resolve("net/minecraftforge/srgutils/0.5.6/srgutils-0.5.6.jar"));
        if (!Files.exists(MAP) || !Files.exists(GAME)) {
            var merged = require(libs.resolve("de/oceanlabs/mcp/mcp_config/" + MCP + "/mcp_config-" + MCP + "-mappings-merged.txt"));
            var official = require(mc.resolve("server-" + MCP + "-mappings.txt"));
            tool("mappings", "-cp", srgUtils.toString(), "tools/Names.java", merged.toString(), official.toString(), MAP.toString());
            // The patches jar only contains classes changed by Forge. First entry wins.
            var jar = BUILD.resolve("local-srg.jar");
            try (var out = new JarOutputStream(Files.newOutputStream(jar)); var base = new JarFile(srg.toFile())) {
                var used = new HashSet<String>();
                for (var file : List.of(patched, srg)) {
                    try (var in = new JarFile(file.toFile())) {
                        for (var entry : Collections.list(in.entries())) {
                            var name = entry.getName();
                            // Some Forge releases include client-side patches in the patch set.
                            if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue;
                            int dollar = name.indexOf('$');
                            if (base.getEntry(name) == null && (dollar < 0 || base.getEntry(name.substring(0, dollar) + ".class") == null)) continue;
                            if (!used.add(name)) continue;
                            out.putNextEntry(new JarEntry(name));
                            try (var data = in.getInputStream(entry)) { data.transferTo(out); }
                            out.closeEntry();
                        }
                    }
                }
            }
            var temp = BUILD.resolve("named-pending.jar");
            tool("map-game", "-jar", renamer.toString(), "--input", jar.toString(), "--output", temp.toString(),
                    "--names", MAP.toString(), "--lib", universal.toString(), "--threads", "4");
            Files.move(temp, GAME, StandardCopyOption.REPLACE_EXISTING);
        }
    }
    static List<Path> classpath() throws Exception {
        var out = new ArrayList<>(List.of(GAME, universal));
        for (var p : files(libs, ".jar")) {
            String rel = libs.relativize(p).toString().replace('\\','/');
            if (rel.startsWith("net/minecraft/") || rel.startsWith("net/minecraftforge/forge/")
                    || rel.contains("/ForgeAutoRenamingTool/") || rel.contains("/jopt-simple/6.")
                    || rel.contains("guava/25.") || rel.contains("/asm/9.2/") || rel.contains("/asm/9.6/")) continue;
            out.add(p);
        }
        return out;
    }
    static void compile(List<Path> source, Path output, Collection<Path> classpath) throws Exception {
        clear(output);
        var options = new ArrayList<>(List.of("-proc:none", "--release", "17", "-g", "-encoding", "UTF-8",
                "-Xlint:unchecked", "-classpath", cp(classpath), "-d", output.toString()));
        source.forEach(p -> options.add(p.toString()));
        if (ToolProvider.getSystemJavaCompiler().run(null, null, null, options.toArray(String[]::new)) != 0)
            throw new IOException("Compilation failed");
    }
    static void jar(Path output, Path... dirs) throws Exception {
        // ZIP stores a local DOS time. An epoch timestamp would vary with the builder's time zone.
        var fixed = java.time.LocalDateTime.of(2025,1,1,0,0);
        try (var jar = new JarOutputStream(Files.newOutputStream(output))) {
            for (var dir : dirs) for (var file : files(dir, "")) {
                var e = new JarEntry(dir.relativize(file).toString().replace('\\', '/'));
                e.setTimeLocal(fixed);
                jar.putNextEntry(e);
                Files.copy(file, jar);
                jar.closeEntry();
            }
        }
    }
    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("java tools/Build.java <empty Forge server directory> [prepare|test|build|fixture|setup]");
        Files.createDirectories(BUILD);
        String action = args.length == 1 ? "build" : args[1];
        if (action.equals("test")) {
            var sources = new ArrayList<>(files(Path.of("src/main/java/dev/regionforge/core"), ".java"));
            sources.add(Path.of("src/main/java/dev/regionforge/api/RegionTask.java"));
            sources.addAll(files(Path.of("src/test/java"), ".java"));
            sources.add(Path.of("tools/installer/Setup.java"));
            sources.add(Path.of("tools/installer/SetupTest.java"));
            var tests = BUILD.resolve("test-classes");
            compile(sources, tests, List.of(tests));
            tool("test", "-ea", "-cp", tests.toString(), "dev.regionforge.core.EngineTest");
            System.out.print(Files.readString(BUILD.resolve("test.log")));
            tool("setup-test", "-ea", "-cp", tests + File.pathSeparator + "tools/installer", "SetupTest");
            System.out.print(Files.readString(BUILD.resolve("setup-test.log")));
            return;
        }
        if (action.equals("setup")) {
            var out = BUILD.resolve("setup-classes");
            compile(List.of(Path.of("tools/installer/Setup.java")), out, List.of(out));
            var target = BUILD.resolve("regionforge-setup.jar");
            var archive = java.util.spi.ToolProvider.findFirst("jar").orElseThrow();
            if (archive.run(System.out, System.err, "--create", "--file", target.toString(), "--main-class", "Setup",
                    "--date", "2025-01-01T00:00:00Z", "-C", out.toString(), ".", "-C", "tools/installer", "libraries.tsv",
                    "-C", "tools/installer", "runtime.tsv") != 0) throw new IOException("Cannot build installer");
            System.out.println("Built " + target);
            return;
        }
        if (!List.of("prepare", "build", "fixture").contains(action)) throw new IllegalArgumentException("Unknown build action");
        setup(Path.of(args[0]));
        if (action.equals("prepare")) return;
        var classes = BUILD.resolve("classes");
        compile(files(Path.of("src/main/java"), ".java"), classes, classpath());
        var named = BUILD.resolve(RELEASE + "-dev.jar");
        jar(named, Path.of("src/main/resources"), classes);
        var prod = BUILD.resolve(RELEASE + ".jar");
        tool("map-mod", "-jar", renamer.toString(), "--input", named.toString(), "--output", prod.toString(),
                "--names", MAP.toString(), "--reverse", "--lib", GAME.toString(), "--lib", universal.toString(), "--threads", "3");
        try (var jar = new JarFile(prod.toFile())) {
            if (jar.getManifest() == null || jar.getManifest().getMainAttributes().getValue("MixinConfigs") == null
                    || jar.getEntry("META-INF/mods.toml") == null || jar.stream().anyMatch(e -> e.getName().startsWith("net/minecraft/")))
                throw new IOException("Invalid distribution");
        }
        System.out.println("Built " + prod);
        if (action.equals("fixture")) {
            var fixture = BUILD.resolve("fixture-classes");
            var deps = classpath();
            deps.add(named);
            compile(files(Path.of("test/fixture/java"), ".java"), fixture, deps);
            var dev = BUILD.resolve("probe-dev.jar");
            jar(dev, Path.of("test/fixture/resources"), fixture);
            var testMod = BUILD.resolve("regionforgeprobe.jar");
            tool("map-fixture", "-jar", renamer.toString(), "--input", dev.toString(), "--output", testMod.toString(),
                    "--names", MAP.toString(), "--reverse", "--lib", GAME.toString(), "--lib", universal.toString(),
                    "--lib", named.toString(), "--threads", "2");
            checkProbe(testMod);
            System.out.println("Built test mod " + testMod);
        }
    }
}

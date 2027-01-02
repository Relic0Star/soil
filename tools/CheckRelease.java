import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/** Inspect a built release without starting the game or changing its contents. */
class CheckRelease {
    static final String MOD = "regionforge-1.20.1-0.5.9.jar", SETUP = "regionforge-setup.jar";
    static final String LOCAL = "RegionForge-1.20.1", PREFIX = LOCAL + "/";
    static void check(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
    static String hash(InputStream stream) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (var data = new DigestInputStream(stream, md)) { data.transferTo(OutputStream.nullOutputStream()); }
        return HexFormat.of().formatHex(md.digest());
    }
    static String hash(Path file) throws Exception { return hash(Files.newInputStream(file)); }
    static void verifyZip(Path archive, Path local, boolean source) throws Exception {
        try (var zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            Set<String> entries = new HashSet<>();
            Set<String> jars = new TreeSet<>();
            String prefix = source ? "RegionForge/" : PREFIX;
            for (var e : Collections.list(zip.entries())) {
                String name=e.getName();
                check(name.startsWith(prefix) && !name.contains("../") && !name.contains("\\"), "Invalid name " + name);
                String key = name.substring(prefix.length());
                check(entries.add(key), "Duplicate name " + key);
                for (String part : key.split("/")) {
                    check(!Set.of(".git",".work","build",".regionforge","libraries","node_modules","logs","world",
                            "crash-reports",".regionforge-test-only","ops.json","usercache.json").contains(part),
                            "Private or generated content " + key);
                }
                check(!key.endsWith(".log") && !key.endsWith(".class") && !key.endsWith(".zip")
                        && !key.endsWith(".jfr") && !key.endsWith(".mca"),"Unexpected artifact " + key);
                if (key.endsWith(".jar")) jars.add(key);
                if (!source) {
                    var file=local.resolve(key);
                    check(Files.isRegularFile(file) && hash(file).equals(hash(zip.getInputStream(e))), "ZIP mismatch " + key);
                }
                if (key.endsWith("eula.txt")) {
                    String text = new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
                    check(text.contains("eula=false") && !text.contains("eula=true"), "EULA already accepted");
                }
            }
            if (source) {
                check(jars.isEmpty(), "Binaries in source");
                check(entries.containsAll(List.of("plugin-bridge/README.md","plugin-bridge/INTEROP.md",
                        "plugin-bridge/BridgeBuild.java","plugin-bridge/Install.java","plugin-bridge/dependencies.lock",
                        "plugin-bridge/BridgeLibraries.java","plugin-bridge/ServerSetup.java","plugin-bridge/server/SERVER-ONLY.txt",
                        "plugin-bridge/test/server-setup.mjs","tools/CheckServer.java",
                        "plugin-bridge/contract/dev/soil/api/Soil.java","plugin-bridge/runtime/dev/soil/runtime/Interconnect.java",
                        "plugin-bridge/forge/src/dev/soil/forge/ForgePermissions.java","plugin-bridge/test/mappings.mjs",
                        "plugin-bridge/examples/where/README.md","plugin-bridge/test/concurrent.mjs",
                        "plugin-bridge/examples/placeholders/README.md","plugin-bridge/examples/placeholders/plugin/plugin.yml",
                        "plugin-bridge/examples/placeholders/plugin/Rules.java","plugin-bridge/examples/placeholders/test/RulesTest.java",
                        "plugin-bridge/examples/quietstop/README.md","plugin-bridge/examples/quietstop/plugin/plugin.yml",
                        "plugin-bridge/examples/quietstop/plugin/QuietStop.java","plugin-bridge/examples/quietstop/plugin/QuietPeriod.java",
                        "plugin-bridge/examples/quietstop/test/QuietPeriodTest.java",
                        "plugin-bridge/examples/placeholders/plugin/SoilPlaceholders.java",
                        "plugin-bridge/test/concurrent-proof.mjs","plugin-bridge/examples/where/plugin/WherePlugin.java",
                        "plugin-bridge/test/farm.mjs","plugin-bridge/test/farm-test.mjs",
                        "plugin-bridge/examples/where/mod/src/example/where/mod/WhereMod.java",
                        "plugin-bridge/examples/where/plugin/plugin.yml","plugin-bridge/examples/where/mod/resources/META-INF/mods.toml",
                        "plugin-bridge/test/integration.mjs","plugin-bridge/test/plugins.json","plugin-bridge/test-results.json",
                        "plugin-bridge/test/common.mjs","plugin-bridge/test/common-profiles.mjs","plugin-bridge/test/auth-failures.mjs",
                        "plugin-bridge/test/common-report.mjs","plugin-bridge/test/common-plugins.json",
                        "plugin-bridge/test/viewer-proof.mjs","plugin-bridge/test/viewer-proof-test.mjs",
                        "plugin-bridge/test/common-suite.mjs","plugin-bridge/test/common-load.mjs","plugin-bridge/test/essentials-play.mjs",
                        "plugin-bridge/test/cmilib-api/LibraryProbe.java","plugin-bridge/test/cmilib-api/plugin.yml",
                        "plugin-bridge/COMMON.md","plugin-bridge/public-plugins.lock","plugin-bridge/common-results.json",
                        "plugin-bridge/runtime/dev/soil/runtime/Authentication.java","plugin-bridge/runtime/dev/soil/runtime/CmiAccess.java",
                        "plugin-bridge/runtime/dev/soil/runtime/EssentialsAccess.java","plugin-bridge/runtime/dev/soil/runtime/PermissionExports.java",
                        "plugin-bridge/runtime/dev/soil/runtime/PluginLibraries.java","plugin-bridge/forge/src/dev/soil/forge/PacketHooks.java",
                        "plugin-bridge/adapters/cmilib/dev/soil/runtime/CmiNative.java",
                        "plugin-bridge/runtime-resources/META-INF/soil-profiles/authme-5.7.0.lock",
                        "plugin-bridge/runtime-resources/META-INF/soil-profiles/authme-6.1.0-spigot-legacy.lock",
                        "plugin-bridge/runtime-resources/META-INF/soil-profiles/authme.properties",
                        "plugin-bridge/forge/resources/META-INF/MANIFEST.MF","plugin-bridge/forge/resources/soilplugins.mixins.json",
                        "plugin-bridge/forge/resources/data/soilplugins/chat_type/formatted.json",
                        "plugin-bridge/forge/src/dev/soil/forge/mixin/PlayPacketMixin.java")),
                        "Incomplete optional plugin bridge sources");
                check(entries.stream().noneMatch(n->n.startsWith("plugin-bridge/build/") ||
                        n.startsWith("plugin-bridge/downloads/") || n.startsWith("plugin-bridge/lab/")), "Bridge working files in source");
                check(entries.containsAll(List.of("tools/Build.java","tools/Release.java","tools/installer/Setup.java",
                    "src/main/java/dev/regionforge/RegionForge.java","test/integration/verify.mjs",
                    "src/main/java/dev/regionforge/core/IndependentRegions.java",
                    "src/main/java/dev/regionforge/core/LoginPacer.java","src/main/java/dev/regionforge/mixin/LoginRandomMixin.java",
                    "src/test/java/dev/regionforge/core/LoginPacerTest.java",
                    "src/main/java/dev/regionforge/core/TrackingFrame.java","src/test/java/dev/regionforge/core/TrackingFrameTest.java",
                    "src/main/java/dev/regionforge/runtime/ActorTicks.java","src/main/java/dev/regionforge/runtime/RandomTicks.java",
                    "src/test/java/dev/regionforge/core/EngineTest.java","src/test/java/dev/regionforge/core/ConcurrencyTest.java",
                    "test/integration/cases.mjs","test/integration/suite.mjs","test/integration/audit.mjs",
                    "test/integration/anvil.mjs","test/integration/crowd-audit.mjs","test/integration/crowd-audit-test.mjs",
                    "test/integration/server-crowd.mjs","test/integration/tick-health.mjs","test/integration/destinations.mjs",
                    "test/integration/travel-proof.mjs","test/integration/travel-proof-test.mjs","test/integration/travel-health-test.mjs",
                    "tools/TravelResults.mjs","docs/results/v0.5.8/travel.json","tools/FieldResults.mjs","tools/field-model.mjs",
                    "docs/results/v0.5.9/travel.json","docs/SERVER-TESTING.md","test/integration/field-proof-test.mjs",
                    "tools/FieldReport.mjs","tools/e5-report.css","docs/E5.html","docs/TRAVEL.html",
                    "test/integration/experiment-proof-test.mjs","test/integration/storage-proof-test.mjs",
                    "test/integration/storage-cases-test.mjs",
                    "test/integration/storage-proof.mjs","test/integration/crowd-terrain.mjs","test/integration/region-audit.mjs",
                    "test/integration/region-audit-test.mjs","test/integration/packing.mjs","test/integration/arrivals.mjs",
                    "test/integration/autosave.mjs","test/integration/tick-index.mjs","tools/storage-cases.mjs",
                    "src/main/java/dev/regionforge/core/TickIndex.java","src/main/java/dev/regionforge/core/SavePacer.java",
                    "src/main/java/dev/regionforge/core/FlushGroup.java","src/main/java/dev/regionforge/core/ArrivalHolds.java",
                    "src/main/java/dev/regionforge/core/SectionEncoding.java","src/test/java/dev/regionforge/core/SectionEncodingTest.java",
                    "src/main/java/dev/regionforge/core/ChunkWarmup.java","src/main/java/dev/regionforge/runtime/DestinationPrep.java",
                    "test/fixture/java/dev/regionforgeprobe/HopperProbe.java","tools/report-model.mjs",
                    "tools/validation-data.mjs","tools/Results.mjs","tools/PlayerReport.mjs","docs/PLAYERS.html",
                    "tools/PluginReport.mjs","docs/PLUGINS.html",
                    "tools/FlightCheck.java","tools/bench-report.html",
                    "test/integration/report.mjs","test/integration/topology.mjs","test/integration/crossover.mjs",
                    "docs/results/v0.5.9/reads-disabled.json","src/main/java/dev/regionforge/core/ReadLease.java",
                    "src/main/java/dev/regionforge/mixin/VillageDistanceMixin.java","src/test/java/dev/regionforge/core/ReadLeaseTest.java",
                    "test/integration/teleport.mjs","test/integration/tracking.mjs","docs/results/v0.5.9/tracking/auto.json","docs/results/v0.5.9/tracking/baseline.json",
                    "docs/results/v0.5.9/tracking/guard.json","docs/results/v0.5.9/tracking/disabled.json",
                    "src/main/java/dev/regionforge/mixin/TrackingRangeMixin.java","src/main/java/dev/regionforge/mixin/TrackingMapAccess.java",
                    "test/integration/residents.mjs","test/integration/compatibility.mjs","test/fixture/java/dev/regionforgeprobe/ResidentProbe.java",
                    "src/test/java/dev/regionforge/core/ResidentTest.java","src/test/java/dev/regionforge/core/CompatibilityTest.java",
                    "src/test/java/dev/regionforge/core/GoalRangeTest.java","src/main/java/dev/regionforge/runtime/EntityRegions.java",
                    "test/fixture/java/dev/regionforgeprobe/RetryProbe.java","src/main/java/dev/regionforge/mixin/PoiRetryMixin.java",
                    "src/main/java/dev/regionforge/core/PacketMode.java","src/main/java/dev/regionforge/mixin/PacketCompressionMixin.java",
                    "src/test/java/dev/regionforge/core/LandingOrderTest.java","src/main/java/dev/regionforge/core/LandingOrder.java","src/main/java/dev/regionforge/mixin/LandingOrderMixin.java",
                    "src/main/java/dev/regionforge/core/BlockPages.java","src/main/java/dev/regionforge/mixin/BlockPageMixin.java",
                    "src/main/java/dev/regionforge/core/DispatchTuner.java","src/test/java/dev/regionforge/core/DispatchTunerTest.java",
                    "test/integration/dispatch.mjs","docs/results/v0.5.9/dispatch-2.json","docs/results/v0.5.9/dispatch-4.json",
                    "docs/results/v0.5.9/dispatch-off.json","docs/results/v0.5.9/dispatch-guard.json",
                    "test/integration/modes.mjs","docs/results/v0.5.9/modes.json",
                    "docs/results/v0.5.9/modes-create.json",
                    "src/main/java/dev/regionforge/core/ChunkDelta.java",
                    "src/main/java/dev/regionforge/core/DryVolume.java",
                    "src/main/java/dev/regionforge/core/PaletteCounts.java",
                    "src/main/java/dev/regionforge/runtime/SectionCounters.java","tools/SectionCountCheck.java","tools/CheckSuite.mjs",
                    "src/test/java/dev/regionforge/core/CoordinatorTest.java","src/test/java/dev/regionforge/core/RegionPackingTest.java",
                    "test/integration/test-policy.mjs","tools/RestoreTestPolicy.mjs",
                    "src/main/java/dev/regionforge/core/PackedSection.java",
                    "src/main/java/dev/regionforge/runtime/PreparedSections.java",
                    "src/test/java/dev/regionforge/core/PackedSectionTest.java","tools/PreparedCheck.java",
                    "docs/results/v0.5.9/prepared-off.json","docs/results/v0.5.9/prepared-direct.json",
                    "src/main/java/dev/regionforge/runtime/StoredHeights.java",
                    "src/main/java/dev/regionforge/mixin/StoredHeightMixin.java",
                    "test/integration/heightmaps.mjs","docs/results/v0.5.9/heightmaps-off.json",
                    "test/integration/palette.mjs","docs/results/v0.5.9/palette.json",
                    "docs/results/v0.5.9/palette-base.json","docs/results/v0.5.9/palette-off.json",
                    "docs/results/v0.5.9/palette-guard.json",
                    "test/integration/drybox.mjs","docs/results/v0.5.9/drybox.json",
                    "docs/results/v0.5.9/drybox-base.json","docs/results/v0.5.9/drybox-off.json",
                    "docs/results/v0.5.9/drybox-guard.json",
                    "test/integration/borders.mjs","docs/results/v0.5.9/borders.json",
                    "docs/results/v0.5.9/borders-base.json","docs/results/v0.5.9/borders-off.json",
                    "docs/results/v0.5.9/borders-guard.json",
                    "test/integration/sweep.mjs","docs/results/v0.5.9/sweep.json",
                    "docs/results/v0.5.9/sweep-base.json","docs/results/v0.5.9/sweep-off.json",
                    "docs/results/v0.5.9/sweep-guard.json",
                    "test/integration/watch.mjs","docs/results/v0.5.9/watch.json",
                    "docs/results/v0.5.9/watch-base.json","docs/results/v0.5.9/watch-off.json",
                    "docs/results/v0.5.9/watch-guard.json",
                    "src/main/java/dev/regionforge/core/SupportBox.java",
                    "src/main/java/dev/regionforge/core/StartupCheck.java",
                    "src/main/java/dev/regionforge/mixin/SupportingBlockMixin.java",
                    "test/integration/support.mjs","docs/results/v0.5.9/support.json",
                    "docs/results/v0.5.9/support-base.json","docs/results/v0.5.9/support-off.json",
                    "docs/results/v0.5.9/support-guard.json",
                    "test/integration/fluids.mjs","docs/results/v0.5.9/fluids.json",
                    "docs/results/v0.5.9/fluids-base.json","docs/results/v0.5.9/fluids-off.json",
                    "docs/results/v0.5.9/fluids-guard.json",
                    "src/main/java/dev/regionforge/core/WalkSection.java","src/test/java/dev/regionforge/core/WalkSectionTest.java",
                    "src/main/java/dev/regionforge/mixin/WalkNeighbourMixin.java","test/integration/walkers.mjs",
                    "docs/results/v0.5.9/walkers.json","docs/results/v0.5.9/walkers-base.json",
                    "docs/results/v0.5.9/walkers-off.json","docs/results/v0.5.9/walkers-guard.json",
                    "src/main/java/dev/regionforge/core/SpawnGrid.java","src/main/java/dev/regionforge/mixin/SpawnCandidateMixin.java",
                    "src/test/java/dev/regionforge/core/SpawnGridTest.java","test/integration/spawning.mjs",
                    "docs/results/v0.5.9/spawning.json","docs/results/v0.5.9/spawning-off.json","docs/results/v0.5.9/spawning-guard.json",
                    "src/main/java/dev/regionforge/core/CapScan.java","src/test/java/dev/regionforge/core/CapScanTest.java",
                    "src/main/java/dev/regionforge/mixin/LocalCapMixin.java","src/main/java/dev/regionforge/mixin/LocalCapAccess.java",
                    "src/main/java/dev/regionforge/mixin/MobCountAccess.java",
                    "docs/results/v0.5.9/caps.json","docs/results/v0.5.9/caps-serial.json","docs/results/v0.5.9/caps-off.json","docs/results/v0.5.9/caps-guard.json",
                    "src/main/java/dev/regionforge/core/SpawnTables.java","src/test/java/dev/regionforge/core/SpawnTableTest.java",
                    "src/main/java/dev/regionforge/mixin/SpawnTableMixin.java","src/main/java/dev/regionforge/mixin/SpawnWeightAccess.java",
                    "test/fixture/java/dev/regionforgeprobe/SpawnTableProbe.java","docs/results/v0.5.9/tables-off.json",
                    "src/main/java/dev/regionforge/core/CpuUsage.java","src/main/java/dev/regionforge/core/WorkerThreads.java",
                    "src/test/java/dev/regionforge/core/CpuUsageTest.java","test/integration/cpu.mjs","test/integration/viewers.mjs",
                    "docs/results/v0.5.9/cpu.json","docs/results/v0.5.9/cpu-guard.json",
                    "docs/results/v0.5.9/viewers.json","docs/results/v0.5.9/viewers-guard.json",
                    "docs/results/v0.5.9/viewers-base.json","docs/results/v0.5.9/viewers-off.json",
                    "src/main/java/dev/regionforge/mixin/ActorEntityMixin.java","test/fixture/java/dev/regionforgeprobe/StepProbe.java",
                    "docs/results/v0.5.9/immediate-2.json","docs/results/v0.5.9/immediate-4.json",
                    "docs/results/v0.5.9/steps-immediate.json","test/integration/steps.mjs","docs/results/v0.5.9/steps.json","docs/results/v0.5.9/steps-guard.json",
                    "src/test/java/dev/regionforge/core/BlockPagesTest.java","test/integration/pages.mjs",
                "src/test/java/dev/regionforge/core/PageRetentionTest.java",
                "docs/results/v0.5.9/pages-expanded.json","docs/results/v0.5.9/pages-fifo.json","docs/results/v0.5.9/pages-pressure.json",
                    "docs/results/v0.5.9/pages.json","docs/results/v0.5.9/pages-base.json",
                    "docs/results/v0.5.9/pages-guard.json","docs/results/v0.5.9/pages-off.json",
                    "src/main/java/dev/regionforge/runtime/BlockRegions.java","src/main/java/dev/regionforge/runtime/TargetJobs.java",
                    "test/fixture/java/dev/regionforgeprobe/BlockJobProbe.java","test/integration/blockjobs.mjs",
                    "docs/results/v0.5.9/blockjobs.json","docs/results/v0.5.9/blockjobs-create.json","docs/results/v0.5.9/blockjobs-disabled.json",
                    "src/test/java/dev/regionforge/core/PacketModeTest.java","test/integration/packets.mjs",
                    "docs/results/v0.5.9/packets.json","docs/results/v0.5.9/packets-off.json",
                    "docs/results/v0.5.9/packets-base.json","docs/results/v0.5.9/packets-guard.json",
                    "src/main/java/dev/regionforge/core/SectionOrder.java","src/main/java/dev/regionforge/mixin/SectionQueryMixin.java",
                    "src/test/java/dev/regionforge/core/SectionOrderTest.java","test/integration/sections.mjs",
                    "docs/results/v0.5.9/sections.json","docs/results/v0.5.9/sections-off.json",
                    "docs/results/v0.5.9/sections-base.json","docs/results/v0.5.9/sections-guard.json",
                    "test/integration/goals.mjs","docs/results/v0.5.9/goals.json",
                    "docs/results/v0.5.9/goals-base.json","docs/results/v0.5.9/goals-guard.json",
                    "test/integration/entities.mjs","test/fixture/java/dev/regionforgeprobe/EntityJobProbe.java",
                    "docs/results/v0.5.9/moving.json","docs/results/v0.5.9/moving-guard.json","docs/results/v0.5.9/moving-disabled.json",
                    "docs/results/v0.5.9/residents.json","docs/results/v0.5.9/sim-guard.json","docs/results/v0.5.9/utility.json","docs/results/v0.5.9/additional.json",
                    "docs/results/v0.5.9/only-2.json","docs/results/v0.5.9/only-4.json","docs/results/v0.5.9/topology.json",
                    "docs/results/v0.5.9/flight.json","docs/results/v0.5.9/long.json",
                    "tools/ClockContention.java","tools/ClockAllocation.java","tools/MeasurePlan.java","docs/results/seed-check-034.json",
                    "docs/API.md","docs/DEVELOPMENT.md","docs/results/v0.5.9/index.json")), "Incomplete source");
                var index=zip.getEntry(prefix+"docs/results/v0.5.9/index.json");
                String evidence=new String(zip.getInputStream(index).readAllBytes(), StandardCharsets.UTF_8);
                check(evidence.contains("\"modSha256\": \""+hash(local.resolve("mods").resolve(MOD))+"\""), "Tests refer to a different mod");
                check(evidence.contains("\"setupSha256\": \""+hash(local.resolve(SETUP))+"\""), "Tests refer to a different launcher");
            } else {
                var link=java.util.regex.Pattern.compile("\\[[^\\]\\n]+\\]\\(([^\\s()]+)\\)");
                for (String key:entries) if (key.endsWith(".md")) {
                    var match=link.matcher(Files.readString(local.resolve(key)));
                    while (match.find()) {
                        String target=match.group(1);
                        if (target.startsWith("https://") || target.startsWith("http://") || target.startsWith("#")) continue;
                        String relative=Path.of(key).resolveSibling(target.split("#",2)[0]).normalize().toString().replace('\\','/');
                        check(entries.contains(relative),"Broken documentation link "+key+" -> "+target);
                    }
                }
                check(entries.containsAll(List.of("plugin-bridge/README.md","plugin-bridge/COMMON.md","plugin-bridge/INTEROP.md",
                        "plugin-bridge/VALIDATION.md","plugin-bridge/examples/where/README.md","plugin-bridge/examples/placeholders/README.md",
                        "plugin-bridge/examples/quietstop/README.md","plugin-bridge/NOTICE.md")),
                        "Missing plugin guide");
                check(jars.equals(Set.of(SETUP,"mods/"+MOD)), "Unexpected server JARs " + jars);
                check(entries.containsAll(List.of("eula.txt","start.bat","start-forge-only.bat","start.sh","user_jvm_args.txt",
                        "config/regionforge.properties","server.properties","README.md","LICENSE","docs/OPERATIONS.md",
                        "docs/VALIDATION.md","docs/API.md","docs/BENCHMARK.html","docs/PLAYERS.html","docs/PLUGINS.html")), "Incomplete distribution");
            }
            System.out.println("PASS " + archive.getFileName() + " (" + entries.size() + " files)");
        }
    }
    static void verifyExample(Path out,ZipFile src,String evidence,String name,String folder,List<String> jars)
            throws Exception {
        try (var example=new ZipFile(out.resolve(name+".zip").toFile())) {
            String root=name+"/";
            String examples="RegionForge/plugin-bridge/examples/"+folder+"/";
            var files=new TreeMap<String,String>();
            for (String jar:jars) {
                var entry=example.getEntry(root+jar);
                check(entry!=null,"Missing example JAR "+jar);
                String digest=hash(example.getInputStream(entry));
                check(evidence.contains("\""+jar.substring(jar.indexOf('/')+1)+"\": \""+digest+"\""),
                        "Untested example "+jar);
                files.put(root+jar,digest);
            }
            files.put(root+"LICENSE",hash(src.getInputStream(src.getEntry("RegionForge/LICENSE"))));
            for (var e:Collections.list(src.entries())) if (e.getName().startsWith(examples)) {
                String relative=e.getName().substring(examples.length());
                files.put(root+(relative.equals("README.md") ? relative : "src/"+relative),hash(src.getInputStream(e)));
            }
            for (var e:Collections.list(example.entries()))
                check(hash(example.getInputStream(e)).equals(files.remove(e.getName())),"Unexpected example file "+e.getName());
            check(files.isEmpty(),"Missing example files "+files.keySet());
        }
    }
    static void verifyOptional(Path out,Path bundle) throws Exception {
        String installer="soil-plugins-installer.jar",api="soil-plugin-api-1.20.1-0.1.5.jar";
        try (var core=new ZipFile(out.resolve("RegionForge-1.20.1-0.5.9-server.zip").toFile());
             var src=new ZipFile(out.resolve("RegionForge-1.20.1-0.5.9-source.zip").toFile());
             var zip=new ZipFile(bundle.toFile())) {
            var expected=new TreeMap<String,String>();
            for(var e:Collections.list(core.entries())) expected.put(e.getName().substring(PREFIX.length()),hash(core.getInputStream(e)));
            String evidence=new String(src.getInputStream(src.getEntry("RegionForge/plugin-bridge/common-results.json"))
                    .readAllBytes(),StandardCharsets.UTF_8);
            for (String name:List.of(installer,api,MOD)) {
                check(evidence.contains("\""+name+"\": \""+hash(out.resolve(name))+"\""),"Untested binary "+name);
            }
            String report=Files.readString(out.resolve(LOCAL+"/docs/PLUGINS.html"));
            check(report.contains(hash(out.resolve(installer))) && report.contains(hash(out.resolve(MOD)))
                    && report.contains("figure data-picture"),"Invalid or stale plugin report");
            expected.put(installer,hash(out.resolve(installer)));
            check(hash(src.getInputStream(src.getEntry("RegionForge/plugin-bridge/COMMON.md")))
                    .equals(expected.get("plugin-bridge/COMMON.md")),"Missing or changed offline plugin guide");
            for(String name:List.of("install-plugins.bat","install-plugins.sh","INSTALL-PLUGINS.txt")) {
                var input=src.getEntry("RegionForge/plugin-bridge/server/"+name);
                String text=new String(src.getInputStream(input).readAllBytes(),StandardCharsets.UTF_8).replace("\r\n","\n");
                if(name.endsWith(".bat")) text=text.replace("\n","\r\n");
                expected.put(name,hash(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))));
            }
            for(var e:Collections.list(zip.entries())) {
                check(e.getName().startsWith("Soil-1.20.1/"),"Unexpected plugin ZIP root");
                String name=e.getName().substring("Soil-1.20.1/".length());
                check(hash(zip.getInputStream(e)).equals(expected.remove(name)),"Unexpected plugin ZIP entry "+name);
            }
            check(expected.isEmpty(),"Missing plugin ZIP entries "+expected.keySet());
            verifyExample(out,src,evidence,"SoilWhere-1.0.0","where",
                    List.of("mods/soilwhere-mod.jar","plugins/soilwhere-plugin.jar"));
            verifyExample(out,src,evidence,"SoilPlaceholders-1.0.0","placeholders",
                    List.of("plugins/soilplaceholders-plugin.jar"));
            verifyExample(out,src,evidence,"SoilQuietStop-1.0.0","quietstop",
                    List.of("plugins/soilquietstop-plugin.jar"));
        }
        System.out.println("PASS optional installer and development API match bridge evidence, empty server settings preserved");
    }
    public static void main(String[] args) throws Exception {
        var out=Path.of(args.length>0?args[0]:"dist").toRealPath();
        var local=out.resolve(LOCAL);
        var hashes=Files.readAllLines(out.resolve("SHA256SUMS.txt"));
        Path bundle=out.resolve("Soil-1.20.1-0.5.9-plugins-0.1.5.zip");
        var expected=new HashSet<>(List.of(MOD,"RegionForge-1.20.1-0.5.9-server.zip",
                "RegionForge-1.20.1-0.5.9-source.zip",LOCAL+"/"+SETUP));
        if (Files.exists(bundle)) expected.addAll(List.of(bundle.getFileName().toString(),"soil-plugins-installer.jar",
                "soil-plugin-api-1.20.1-0.1.5.jar","SoilWhere-1.0.0.zip","SoilPlaceholders-1.0.0.zip","SoilQuietStop-1.0.0.zip"));
        check(hashes.size()==expected.size(),"Checksum count");
        for(String line:hashes){
            String[] parts=line.split("  ",2);
            check(parts.length==2 && expected.remove(parts[1]),"Unexpected or repeated checksum");
            Path file=out.resolve(parts[1]).normalize();
            check(file.startsWith(out) && hash(file).equals(parts[0]),"Digest mismatch " + file);
        }
        check(hash(out.resolve(MOD)).equals(hash(local.resolve("mods").resolve(MOD))),"Mod mismatch");
        try (var jar=new java.util.jar.JarFile(out.resolve(MOD).toFile())) {
            check(jar.getManifest().getMainAttributes().getValue("MixinConfigs").equals("regionforge.mixins.json"),"Missing mixin registration");
            try (var config=jar.getInputStream(jar.getJarEntry("regionforge.mixins.json"))) {
                check(new String(config.readAllBytes(),StandardCharsets.UTF_8).contains("\"LoginRandomMixin\""),"Missing login Mixin");
            }
            for(String type:List.of("core/IndependentRegions","core/GoalRange","runtime/PlayerQueries","runtime/EntityRegions",
                    "runtime/BlockRegions","runtime/TargetJobs","mixin/LandingOrderMixin","core/LandingOrder",
                    "core/LoginPacer","mixin/LoginRandomMixin",
                    "mixin/SectionQueryMixin","core/SectionOrder","mixin/PacketCompressionMixin","mixin/PoiRetryMixin","mixin/GoalAccess","mixin/TemptPlayerMixin","mixin/LookPlayerMixin","mixin/HostilePlayerMixin",
                    "mixin/EntityDataMixin","core/TrackingFrame","mixin/TrackingWindowMixin","runtime/TrackingWindow","core/OwnerGate","api/RegionScheduler","runtime/LivePhase",
                    "runtime/ScheduledCallbacks","runtime/ActorTicks","runtime/RandomTicks","runtime/DropMerges",
                    "core/Compatibility","core/CampfireCycle","runtime/PlayerRegions","runtime/CampfireClocks","runtime/ModReview",
                    "runtime/FurnaceClocks","runtime/HopperTransfer","mixin/WireSignalMixin","mixin/PoiOwnerMixin"))
                check(jar.getEntry("dev/regionforge/"+type+".class")!=null,"Missing runtime class "+type);
            check(jar.stream().noneMatch(e->e.getName().contains("regionforgeprobe")||e.getName().startsWith("net/minecraft/")),
                    "Test or game classes bundled in mod");
        }
        String defaults = Files.readString(local.resolve("config/regionforge.properties"));
        for(String policy:List.of("block-entity-clocks=true","small-section-queries=true","fast-packet-compression=false","center-first-transfers=true",
                "login-approvals-per-tick=0"))
            check(defaults.lines().anyMatch(policy::equals),"Missing or changed default " + policy);
        verifyZip(out.resolve("RegionForge-1.20.1-0.5.9-server.zip"),local,false);
        verifyZip(out.resolve("RegionForge-1.20.1-0.5.9-source.zip"),local,true);
        if (Files.exists(bundle)) verifyOptional(out,bundle);
        Properties settings=new Properties();
        try (var in=Files.newBufferedReader(local.resolve("config/regionforge.properties"))) { settings.load(in); }
        check(settings.getProperty("trusted-mods").isBlank(),"Trust list not empty");
        check("strict".equals(settings.getProperty("compatibility-profile")),"Unexpected compatibility preset");
        for (String feature:List.of("dimensions","entities","scheduled","random","machines","hoppers","furnaces","campfires"))
            check("".equals(settings.getProperty("reviewed-mods."+feature)),"Nonempty review or missing key "+feature);
        for (String feature:List.of("player-clocks","entity-clocks","independent-campfires"))
            check("true".equals(settings.getProperty(feature)),"Missing clock "+feature);
        for(String key:List.of("enabled","parallel-chunk-reads","scheduled-ticks","parallel-scheduled-callbacks",
                "parallel-circuits","parallel-random-ticks","entity-ticks","idle-villagers","independent-tasks",
                "independent-item-merges","independent-furnaces","machine-ticks","hopper-transfers","fast-tracking","tracking-window","entity-data-index","goal-player-filter","small-section-queries","settled-poi-reads","lease-chunk-cache","local-mob-cap-scan","reuse-spawn-tables"))
            check("true".equals(settings.getProperty(key)),"Release switch missing or disabled: "+key);
        check("false".equals(settings.getProperty("fast-packet-compression")),"Packet compression must be opt-in");
        check("0".equals(settings.getProperty("login-approvals-per-tick")),"Login pacing must be opt-in");
        check("auto".equals(settings.getProperty("parallel-dimensions")),"Dimension policy");
        String players=Files.readString(local.resolve("docs/PLAYERS.html"));
        check(players.contains(hash(out.resolve(MOD))) && players.contains("figure data-picture")
                && players.contains("E5-2666 v3"),"Invalid or stale player report");
        String page=Files.readString(local.resolve("docs/BENCHMARK.html"));
        check(page.contains(hash(out.resolve(MOD)))&&!page.contains("/*DATA*/"),"Invalid or stale benchmark report");
        check(Files.readString(local.resolve("docs/VALIDATION.md")).contains(hash(out.resolve(MOD))),"Stale measured results");
        Properties game=new Properties();
        try (var in=Files.newBufferedReader(local.resolve("server.properties"))) { game.load(in); }
        check("true".equals(game.getProperty("online-mode")) && "127.0.0.1".equals(game.getProperty("server-ip"))
                && "minecraft:normal".equals(game.getProperty("level-type")) && "survival".equals(game.getProperty("gamemode")),
                "Bad game settings");
        for(String name:List.of("world","logs","usercache.json","ops.json","banned-players.json",".regionforge-test-only"))
            check(Files.notExists(local.resolve(name)), "Used installation: " + name);
        try(var all=Files.list(local.resolve("mods"))){check(all.count()==1,"Unexpected mods");}
        var cmd = Path.of(System.getProperty("java.home"),"bin","java").toString();
        var verify=new ProcessBuilder(cmd,"-jar",SETUP,"--verify").directory(local.toFile()).inheritIO().start();
        check(verify.waitFor()==0,"Installed runtime failed verification");
        var preflight=new ProcessBuilder(cmd,"-jar",SETUP).directory(local.toFile())
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        check(preflight.waitFor()==3,"First start should require explicit EULA acceptance");
        System.out.println("PASS hashes, local runtime, empty trust list, server settings, first-run gate and isolated mod");
    }
}

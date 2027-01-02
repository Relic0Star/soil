package dev.regionforge.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** All policy is read once at server startup. Unknown values never enable concurrency. */
public record Settings(boolean enabled, int workers, int cellChunks, int minQueueSize, int minBatch,
                       boolean scheduledTicks, boolean parallelWorlds, int worldWorkers, Set<String> trustedMods,
                       boolean machineTicks, int minMachines, boolean chunkReads,
                       boolean entityTicks, int minEntities, boolean independentTasks, boolean itemMerges, int minMergeItems,
                       boolean scheduledCallbacks, int minCallbacks, boolean independentFurnaces, boolean idleVillagers,
                       boolean randomTicks, int minRandomTicks, boolean circuits, boolean hopperTransfers, boolean fastTracking, boolean trackingWindow, boolean entityDataIndex, boolean goalPlayerFilter,
                       boolean settledPoiReads, boolean leaseChunkCache, boolean playerClocks, boolean campfireClocks, boolean entityClocks, boolean sectionQueries, boolean fastPackets, boolean centerFirst, boolean arrivalHolds, boolean blockEntityClocks, boolean blockPages, boolean ownerBatching, boolean spawnCandidates, boolean adaptiveDispatch, boolean walkNeighbours, boolean emptyFluidFinish, boolean supportLookup, boolean chunkDelta, boolean movementScan, boolean drySectionScan, boolean paletteCounts, boolean uniformSectionWrites, boolean mixedSectionWrites, boolean parallelFlush, boolean paceSaves, boolean randomIndex, boolean skipStoredHeights, boolean prepareCounts, boolean retainPages, boolean borderSearch, boolean localCaps, boolean spawnTables, boolean expandedPages,
                       int loginBudget, Compatibility.Review review) {
    private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_]{1,63}");
    private static final Set<String> BUILT_INS = Set.of("minecraft", "forge", "regionforge");
    public static final String DEFAULTS = """
            # RegionForge 0.5.9 / Forge 1.20.1. Restart after changing this file.
            # 0 = choose from CPU count. 1 disables parallel region preparation.
            enabled=true
            workers=0
            # Additional Forge login barriers released per tick. 0 = no pacing.
            # 1..16 can smooth bursts at the cost of queueing new connections.
            login-approvals-per-tick=0
            cell-chunks=4
            scheduled-ticks=true
            min-queue-size=8
            min-batch=256
            # Run homogeneous batches of vanilla water or sand/gravel callbacks
            # on region workers. Mutations go back to the level owner.
            parallel-scheduled-callbacks=true
            min-callbacks=64
            # Only complete waves of repeaters, observers or redstone lamps.
            parallel-circuits=true
            # Contiguous vanilla grass, farmland and crop random ticks.
            # Vanilla still chooses chunks, positions, weather and speed.
            parallel-random-ticks=true
            # Cache only the absence of both random callbacks at a position.
            # Empty Forge only. Vanilla still samples every random position.
            random-tick-index=true
            min-random-ticks=16

            # Decode detached chunk data in memory.
            parallel-chunk-reads=true

            # Full ticks for isolated groups of supported vanilla entities.
            # Uses at least 8 chunks per cell and a one-cell exclusion ring.
            # Unknown mods lock this to serial. Profile with /regionforge status.
            entity-ticks=true
            min-entities=8
            # Only awake, unbound adults in vanilla IDLE or REST.
            # All POI loading, claiming and release remain on the level owner.
            idle-villagers=true
            # Read village distances locally only when vanilla has no pending graph edges.
            settled-poi-reads=true
            # Positive full-chunk lookups local to a single uninterrupted worker read.
            lease-chunk-cache=true
            # Retain a read lock for up to 16 visits if no writer is queued.
            # Wake workers together only after the exclusive effects finish.
            owner-batching=true
            # Opt in on a clean server. Compare 16 pairs of already eligible
            # batches per workload, then use the faster route for 600 ticks.
            # Every batch is visited once. min-entities remains a hard floor.
            adaptive-entity-batches=false
            # Narrow spawn player searches only in a clean Forge world with 4..64 players.
            # ChunkMap still decides the exact distance and spectator rules.
            spawn-player-filter=true
            # Scan vanilla's immutable nearby-player list by index during natural spawning.
            # Never cache per-player counts or decisions. Compare the first 128 answers.
            local-mob-cap-scan=true
            # Reuse the immutable weighted list only after an unchanged Forge event.
            # Extra mods, subclass entries and any edits use the original rebuild.
            reuse-spawn-tables=true
            # Skip repeated neutral neighbor checks in a single pathfinding section.
            # The first 128 matches are compared with the original Forge visitor.
            walk-neighbour-filter=true
            # Keep Forge fluid scanning, currents and water-state transitions.
            # When the resulting fluid map is empty, skip the empty reductions.
            empty-fluid-finish=true
            # Find a supporting full cube in loaded chunks. Fall back for
            # special collision shapes and missing or unsupported neighbours.
            supporting-block-search=true
            # Narrow the shape lookup for short movements through air and
            # ordinary full blocks. Collision resolution stays in the game.
            movement-block-search=true
            # Extend an enabled short movement or supporting-block search
            # across at most four loaded chunks after stock parity checks.
            chunk-border-search=true
            # Only skip a fluid loop when every section touched by the
            # exact Forge volume is known to contain no fluid at all.
            dry-section-filter=true
            # Fold repeated local ids when loading a block section. The original
            # palette, counters and callbacks remain authoritative.
            section-palette-counts=true
            # In unmodded automatic mode, encode an identical block palette
            # once instead of expanding it to a temporary 4096-entry array.
            uniform-section-writes=true
            # Optimize the numeric block palette conversion during an owner-thread save.
            mixed-section-writes=true
            # Allow distinct vanilla region files to be written in parallel during a synchronous flush.
            parallel-region-flush=true
            # Pre-save dirty overworld chunks on the owner thread before the normal checkpoint.
            paced-autosave=true
            # A fully restored chunk has no missing heightmaps to prime.
            skip-stored-heightmaps=true
            # Count detached packed IDs on the bounded decoder pool.
            # Only matching bytes and fully verified counts may be reused.
            prepare-section-counts=true

            # Cross-tick detached work. No Minecraft objects on these workers.
            independent-tasks=true
            # Follow each online session with a regional timer, including teleports.
            player-clocks=true
            # Only detached computations requested by mods for a loaded entity.
            # This does not allow live entity callbacks on regional workers.
            entity-clocks=true
            # Mod-requested detached work for a specific loaded block entity.
            # Never moves its ticker, inventory or capabilities off the owner.
            block-entity-clocks=true
            # Only stable interior steps of loaded, lit vanilla campfires.
            independent-campfires=true
            # Advance validated, already-lit vanilla cooking cycles independently.
            # Inventory changes, refuelling and output stay on the level thread.
            independent-furnaces=true
            # Search for stationary item neighbours on those clocks. Vanilla
            # validates and merges the stacks on a later owner tick.
            independent-item-merges=true
            min-merge-items=8

            # Vanilla furnaces while cooking, and hoppers on cooldown. Unknown mods
            # disable direct block entity ticking independently of scheduled ticks.
            machine-ticks=true
            min-machines=96
            # Permit vanilla hopper transport only between two closed vanilla
            # barrels without loot tables. No carts, ground pickups or chests.
            hopper-transfers=true

            # Avoid creating an empty passenger stream during player tracking.
            # Only for the vanilla + Forge + RegionForge combination in auto mode.
            fast-tracking=true
            # Reuse a conservative player-movement filter in large, unmodded tracking maps.
            tracking-window=true
            # Use the original live data entries after a locked vanilla lookup.
            # Disabled with any additional mod, even one listed in trusted-mods.
            entity-data-index=true
            # Conservative, uncached player range checks for stock AI only.
            # Never used with a third-party mod or fewer than four players.
            goal-player-filter=true
            # Read the current section map directly for small entity boxes.
            # Keep the vanilla traversal for large boxes and any other mod.
            small-section-queries=true
            # Optional. Faster compression for medium-to-large outgoing play packets.
            # Uses more bandwidth on some maps. Extra mods and safe/off disable it.
            fast-packet-compression=false
            # Visit the same destination chunks center-first on distant moves only.
            # Fallback for safe/off or any third-party mod. No extra load ticket.
            center-first-transfers=true
            # Keep up to 16 destinations briefly during large same-tick
            # teleports. Stock worlds only. Never persists a force-load.
            arrival-holds=true
            # Retain the original player, ticket and entity handling. Only
            # visit chunks that enter or leave a view after a small move.
            chunk-watch-delta=true
            # Decode frequently read, unmodified vanilla block states lazily.
            # Retire on palette write, resize or read. Default limit is 512 pages.
            block-page-cache=true
            # Give a recently reused page a bounded second chance during eviction.
            # Only applies when block-page-cache is active.
            protect-hot-pages=true
            # Optional larger working set. 2048 pages instead of 512, with
            # the same per-tick admission limit. Up to 32 MiB of cells with
            # compressed object pointers, or 64 MiB without compression.
            expanded-block-cache=false

            # auto: vanilla dimensions only. A third-party mod locks this to serial
            # unless its exact mod ID has been audited and explicitly listed below.
            # off: keep Forge's original single-threaded level loop.
            parallel-dimensions=auto
            dimension-workers=2
            # Comma-separated exact mod IDs. This is an operator trust decision.
            # Leave empty for unknown packs. No wildcards.
            trusted-mods=
            # Strict by default. The optional utility profile checks an exact
            # set of mod JARs and only allows furnace and campfire clocks.
            compatibility-profile=strict
            # Additional per-feature approval after an operator audit only.
            # A hopper transfer requires both machines and hoppers.
            reviewed-mods.dimensions=
            reviewed-mods.entities=
            reviewed-mods.scheduled=
            reviewed-mods.random=
            reviewed-mods.machines=
            reviewed-mods.hoppers=
            reviewed-mods.furnaces=
            reviewed-mods.campfires=
            """;

    public static Settings load(Path path) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        if (Files.notExists(path)) Files.writeString(path, DEFAULTS, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        // Properties treats a BOM as part of the first key and accepts NUL
        // bytes as unknown keys. That can silently undo enabled=false after
        // an editor change or an interrupted write. Never rewrite the input.
        String text = Files.readString(path, StandardCharsets.UTF_8);
        if (text.startsWith("\ufeff")) text = text.substring(1);
        if (text.indexOf('\0') >= 0) throw new IOException("NUL in regionforge.properties");
        Properties p = new Properties();
        p.load(new StringReader(text));
        for (String key : p.stringPropertyNames()) {
            if (key.indexOf('\ufeff') >= 0 || key.indexOf('\0') >= 0)
                throw new IOException("Unexpected character in a regionforge.properties key");
        }
        return parse(p, Runtime.getRuntime().availableProcessors());
    }

    public static Settings parse(Properties p, int cpu) {
        int workers = integer(p, "workers", 0, 0, 32);
        if (workers == 0) workers = Math.max(1, Math.min(8, cpu / 2));
        int cell = integer(p, "cell-chunks", 4, 1, 64);
        String mode = p.getProperty("parallel-dimensions", "auto").trim().toLowerCase(Locale.ROOT);
        if (!Set.of("auto", "off").contains(mode)) throw new IllegalArgumentException("parallel-dimensions must be auto or off");
        var ids = new TreeSet<String>();
        for (String raw : p.getProperty("trusted-mods", "").split(",")) {
            String id = raw.trim();
            if (id.isEmpty()) continue;
            if (!MOD_ID.matcher(id).matches()) throw new IllegalArgumentException("Invalid trusted mod ID: " + id);
            ids.add(id);
        }
        return new Settings(flag(p,"enabled",true), workers, cell, integer(p,"min-queue-size",8,1,65536),
                integer(p,"min-batch",256,2,65536), flag(p,"scheduled-ticks",true), mode.equals("auto"),
                integer(p,"dimension-workers",2,1,8), Set.copyOf(ids), flag(p,"machine-ticks",true),
                integer(p,"min-machines",96,2,65536), flag(p,"parallel-chunk-reads",true),
                flag(p,"entity-ticks",true), integer(p,"min-entities",8,2,65536), flag(p,"independent-tasks",true),
                flag(p,"independent-item-merges",true), integer(p,"min-merge-items",8,2,4096),
                flag(p,"parallel-scheduled-callbacks",true), integer(p,"min-callbacks",64,2,65536),
                flag(p,"independent-furnaces",true), flag(p,"idle-villagers",true),
                flag(p,"parallel-random-ticks",true), integer(p,"min-random-ticks",16,2,65536),
                flag(p,"parallel-circuits",true), flag(p,"hopper-transfers",true), flag(p,"fast-tracking",true), flag(p,"tracking-window",true), flag(p,"entity-data-index",true), flag(p,"goal-player-filter",true),
                flag(p,"settled-poi-reads",true), flag(p,"lease-chunk-cache",true),
                flag(p,"player-clocks",true), flag(p,"independent-campfires",true), flag(p,"entity-clocks",true),
                flag(p,"small-section-queries",true), flag(p,"fast-packet-compression",false),
                flag(p,"center-first-transfers",true), flag(p,"arrival-holds",true), flag(p,"block-entity-clocks",true), flag(p,"block-page-cache",true), flag(p,"owner-batching",true),
                flag(p,"spawn-player-filter",true), flag(p,"adaptive-entity-batches",false),
                flag(p,"walk-neighbour-filter",true), flag(p,"empty-fluid-finish",true),
                flag(p,"supporting-block-search",true), flag(p,"chunk-watch-delta",true), flag(p,"movement-block-search",true), flag(p,"dry-section-filter",true), flag(p,"section-palette-counts",true), flag(p,"uniform-section-writes",true), flag(p,"mixed-section-writes",true), flag(p,"parallel-region-flush",true), flag(p,"paced-autosave",true), flag(p,"random-tick-index",true), flag(p,"skip-stored-heightmaps",true), flag(p,"prepare-section-counts",true), flag(p,"protect-hot-pages",true), flag(p,"chunk-border-search",true), flag(p,"local-mob-cap-scan",true), flag(p,"reuse-spawn-tables",true), flag(p,"expanded-block-cache",false),
                integer(p,"login-approvals-per-tick",0,0,16), Compatibility.Review.parse(p));
    }
    public SortedSet<String> untrusted(Collection<String> installed) {
        var rest = new TreeSet<>(installed);
        rest.removeAll(BUILT_INS);
        rest.removeAll(trustedMods);
        return Collections.unmodifiableSortedSet(rest);
    }
    public static Settings disabled() {
        return new Settings(false, 1, 4, 8, 256, false, false, 1, Set.of(), false, 96, false, false, 8, false, false, 8, false, 64, false, false, false, 16, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, 0, Compatibility.Review.strict());
    }
    private static int integer(Properties p, String key, int fallback, int min, int max) {
        int i;
        try { i = Integer.parseInt(p.getProperty(key, Integer.toString(fallback)).trim()); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Invalid number for " + key); }
        if (i < min || i > max) throw new IllegalArgumentException(key + " must be " + min + ".." + max);
        return i;
    }
    private static boolean flag(Properties p, String key, boolean fallback) {
        return switch (p.getProperty(key, Boolean.toString(fallback)).trim().toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Invalid boolean for " + key);
        };
    }
}

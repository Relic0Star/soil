package dev.regionforge.runtime;

import dev.regionforge.RegionForge;
import dev.regionforge.core.*;
import static dev.regionforge.core.Compatibility.Feature.*;
import dev.regionforge.mixin.ChunkOwnerAccess;
import dev.regionforge.mixin.LevelOwnerAccess;
import dev.regionforge.mixin.TimeTrackerAccess;
import net.minecraft.server.MinecraftServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.util.thread.SidedThreadGroups;
import net.minecraftforge.server.timings.TimeTracker;

import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

public final class Engine implements AutoCloseable {
    private final MinecraftServer server;
    public final Settings settings;
    public final BarrierPool regions;
    public final DecodePool decoders;
    public final FlushGroup writers;
    private final java.nio.file.Path worldPath;
    private volatile boolean permitFlush, permitPacing;
    private final SavePacer savePacer = new SavePacer(System::nanoTime);
    private final SaveTimings saveTimings = new SaveTimings();
    private final WorldSaves worldSaves;
    public final RegionMailbox<ResourceKey<Level>> tasks;
    private final BooleanSupplier parallelTasks;
    private boolean startingTick;
    public final IndependentRegions<ResourceKey<Level>> clocks;
    public final PlayerRegions players;
    public final EntityRegions entityJobs;
    public final BlockRegions blockJobs;
    final DestinationPrep destinations;
    public final BlockPages blockPages;
    public final TickIndex tickIndex;
    public final DropMerges merges;
    public final FurnaceClocks furnaces;
    public final CampfireClocks campfires;
    final RegionActivity activity = new RegionActivity();
    final HandoffTrace handoffs = new HandoffTrace();
    public final OperationAudit operations = new OperationAudit();
    public final DimensionTicks dimensions;
    public final Compatibility compatibility;
    private final Map<LevelTicks<?>, ServerLevel> owners = new IdentityHashMap<>();
    private final LongAdder blocks = new LongAdder(), fluids = new LongAdder(), groups = new LongAdder();
    private final LongAdder machines = new LongAdder(), machineBatches = new LongAdder();
    private final LongAdder hopperBatches = new LongAdder(), hopperTicks = new LongAdder(), hopperTransfers = new LongAdder();
    private final LongAdder hopperCalls = new LongAdder();
    private final LongAdder hopperBuffered = new LongAdder();
    private final AtomicInteger hopperPeak = new AtomicInteger();
    private final LongAdder actorBatches = new LongAdder(), actorGroups = new LongAdder(), actorHandoffs = new LongAdder();
    private final LongAdder animalTicks = new LongAdder(), itemTicks = new LongAdder();
    private final LongAdder fallingTicks = new LongAdder(), orbTicks = new LongAdder();
    private final LongAdder ownerActors = new LongAdder(), actorRounds = new LongAdder();
    private final AtomicInteger actorBatchPeak = new AtomicInteger();
    private final LongAdder villagerTicks = new LongAdder(), poiCalls = new LongAdder();
    private final LongAdder retryDraws = new LongAdder();
    private final LongAdder distanceHits = new LongAdder();
    private final LongAdder settledReads = new LongAdder(), pendingReads = new LongAdder();
    private final LongAdder chunkHits = new LongAdder(), chunkMisses = new LongAdder();
    final boolean vanillaOrbs, stockModSet;
    private final boolean vanillaTracking;
    public final String hookStatus;
    // Created before the engine is published. Only a level's owner advances
    // its tuner. No cross-level timing, no new eligibility from this map.
    private final Map<ServerLevel, DispatchTuner> dispatch = new IdentityHashMap<>();
    private final TickHealth health = new TickHealth();
    private final CpuUsage cpu;
    private volatile boolean permitTracking, permitDataIndex, permitGoalFilter, permitSpawnFilter, permitSections, permitFastPackets, permitCenterFirst;
    private final LongAdder orderedTransfers = new LongAdder(), orderedChunks = new LongAdder();
    private final LongAdder fastPackets = new LongAdder(), fastPacketBytes = new LongAdder();
    private final LongAdder sectionQueries = new LongAdder();
    private volatile boolean permitSpawnTables;
    private final StartupCheck tableCheck=new StartupCheck();
    private final LongAdder reusedTables=new LongAdder(), nonemptyTables=new LongAdder();
    private volatile boolean permitLocalCaps;
    private final StartupCheck localCapCheck = new StartupCheck();
    private final LongAdder capAllowed=new LongAdder(), capDenied=new LongAdder(), capWorker=new LongAdder();
    private final StartupCheck walkWitness = new StartupCheck();
    private volatile boolean permitWalk, permitDry, permitSupport, permitDelta;
    private final LongAdder watchStayed = new LongAdder(), watchShifted = new LongAdder(),
            watchChanged = new LongAdder(), watchSkipped = new LongAdder();
    public final SectionCounters sectionCounters = new SectionCounters();
    public final PreparedSections preparedSections = new PreparedSections();
    private volatile boolean permitPaletteCounts, permitStoredHeights, permitUniformWrites, permitMixedWrites;
    private long uniformWrites, mixedWrites, convertedSections, compactedSections;
    private volatile boolean permitArrivals;
    public final StoredHeights heights = new StoredHeights();
    private volatile boolean permitDrySection;
    private final StartupCheck dryCheck = new StartupCheck();
    private final LongAdder dryVolumes = new LongAdder(), dryRegional = new LongAdder(),
            dryFallback = new LongAdder(), dryBlocks = new LongAdder();
    private volatile boolean permitMovement;
    private final StartupCheck movementCheck = new StartupCheck();
    private final StartupCheck movementBorderCheck = new StartupCheck();
    private final LongAdder movementBorder = new LongAdder();
    private final LongAdder movementFast = new LongAdder(), movementRegional = new LongAdder(),
            movementFallback = new LongAdder(), movementEmpty = new LongAdder();
    private final StartupCheck supportCheck = new StartupCheck();
    private final StartupCheck supportBorderCheck = new StartupCheck();
    private final LongAdder supportBorder = new LongAdder();
    private final LongAdder supportFast = new LongAdder(), supportRegional = new LongAdder(),
            supportFallback = new LongAdder();
    private final LongAdder dryFinishes = new LongAdder(), regionalDry = new LongAdder();
    private final LongAdder walkFast = new LongAdder(), walkRegional = new LongAdder(), walkFallback = new LongAdder();
    private final LongAdder walkVertical = new LongAdder();
    private final LongAdder spawnAny = new LongAdder(), spawnLists = new LongAdder();
    private final LongAdder spawnBuilds = new LongAdder(), spawnExcluded = new LongAdder();
    private final LongAdder goalQueries = new LongAdder(), goalExcluded = new LongAdder();
    private final LongAdder indexedEntries = new LongAdder();
    private final LongAdder trackingBuilds = new LongAdder(), trackingVisits = new LongAdder(), trackingSkips = new LongAdder();
    private final LongAdder absentTracking = new LongAdder();
    private final LongAdder emptyTracking = new LongAdder(), mountedTracking = new LongAdder();
    private final AtomicInteger actorPeak = new AtomicInteger();
    private volatile boolean permitActors, permitCallbacks, permitRandom;
    private final LongAdder randomBatches = new LongAdder(), randomGroups = new LongAdder(), randomCalls = new LongAdder();
    private final LongAdder cropTicks = new LongAdder(), soilTicks = new LongAdder(), grassTicks = new LongAdder();
    private final AtomicInteger randomPeak = new AtomicInteger();
    private final LongAdder callbackBatches = new LongAdder(), callbackGroups = new LongAdder(), callbackCalls = new LongAdder();
    private final LongAdder blockCallbacks = new LongAdder(), fluidCallbacks = new LongAdder();
    private final LongAdder circuitCallbacks = new LongAdder();
    private final AtomicInteger callbackPeak = new AtomicInteger();
    private volatile boolean permitMachines;
    private volatile boolean enabled, permitWorlds, preparationHealthy = true;
    private volatile String reason;
    private String mode = "auto"; // Server thread only.
    private final AtomicBoolean closed = new AtomicBoolean();

    public Engine(MinecraftServer server, Settings settings) {
        this.server = server;
        this.settings = settings;
        destinations = new DestinationPrep(server,settings.enabled());
        // Even a trusted extension can change passenger enumeration. Keep this
        // optimization separate from the operator's world-parallelism allowlist.
        // Check the actual transformed classes, independent of the class
        // loader that constructed the Mixin plugin during mod discovery.
        var ids=ModList.get().getMods().stream().map(m->m.getModId()).toList();
        boolean stock=BootMixins.inspect(ids)==BootMixins.STANDARD;
        stockModSet = stock;
        boolean pages=RandomTicks.Indexed.class.isAssignableFrom(net.minecraft.world.level.chunk.PalettedContainer.class);
        boolean tracking=TrackingWindow.Owner.class.isAssignableFrom(net.minecraft.server.level.ChunkMap.class);
        vanillaTracking = stock && pages && tracking;
        hookStatus="forgeModSet="+(stock?"base":"extended")+" pageHook="+pages+" trackingHook="+tracking
                +" vanillaOptimizations="+vanillaTracking;
        blockPages = new BlockPages(server.getRunningThread(),settings.enabled() && vanillaTracking && settings.blockPages(), settings.retainPages(), settings.expandedPages());
        permitTracking = settings.fastTracking();
        permitDataIndex = settings.entityDataIndex();
        permitGoalFilter = settings.goalPlayerFilter();
        permitSpawnTables = settings.spawnTables();
        permitLocalCaps = settings.localCaps();
        permitSpawnFilter = settings.spawnCandidates();
        permitWalk = settings.walkNeighbours();
        permitDry = settings.emptyFluidFinish();
        permitSupport = settings.supportLookup();
        permitMovement = settings.movementScan();
        permitDrySection = settings.drySectionScan();
        permitPaletteCounts = settings.paletteCounts();
        tickIndex = new TickIndex(server.getRunningThread(),settings.enabled() && vanillaTracking
                && settings.randomTicks() && settings.randomIndex());
        permitUniformWrites = settings.uniformSectionWrites();
        permitMixedWrites = settings.mixedSectionWrites();
        permitFlush = settings.parallelFlush();
        permitPacing = settings.paceSaves();
        worldSaves = new WorldSaves(server.overworld());
        writers = new FlushGroup(Math.min(4,settings.workers()),SidedThreadGroups.SERVER);
        worldPath = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toAbsolutePath().normalize();
        permitArrivals = settings.arrivalHolds();
        permitStoredHeights = settings.skipStoredHeights();
        permitSections = settings.sectionQueries();
        permitFastPackets = settings.fastPackets();
        permitCenterFirst = settings.centerFirst();
        permitDelta = settings.chunkDelta();
        vanillaOrbs = !ModList.get().isLoaded("clumps");
        compatibility = ModReview.evaluate(settings);
        regions = new BarrierPool("RegionForge-Region", settings.workers(), SidedThreadGroups.SERVER);
        decoders = new DecodePool(Math.min(4, settings.workers()), SidedThreadGroups.SERVER, net.minecraft.Util.ioPool());
        tasks = new RegionMailbox<>(regions, settings.cellChunks(), 8192, 512);
        parallelTasks = () -> enabled && !profiling() && server.getProfiler() == InactiveProfiler.INSTANCE;
        clocks = new IndependentRegions<>(settings.workers(), settings.cellChunks(), 8192, 512, SidedThreadGroups.SERVER);
        players = new PlayerRegions(this, server);
        entityJobs = new EntityRegions(this, server);
        blockJobs = new BlockRegions(this, server);
        merges = new DropMerges(this, server);
        furnaces = new FurnaceClocks(this);
        campfires = new CampfireClocks(this);
        dimensions = new DimensionTicks(server, settings.worldWorkers());
        cpu = new CpuUsage(server.getRunningThread(), regions::cpuNanos, clocks::cpuNanos,
                dimensions::cpuNanos, decoders::cpuNanos);
        for (ServerLevel level : server.getAllLevels()) {
            if (vanillaTracking && settings.adaptiveDispatch()) dispatch.put(level,new DispatchTuner());
            owners.put(level.getBlockTicks(), level);
            owners.put(level.getFluidTicks(), level);
        }
        enabled = settings.enabled();
        preparedSections.setEnabled(prepareCounts());
        permitMachines = settings.machineTicks();
        permitActors = settings.entityTicks();
        permitCallbacks = settings.scheduledCallbacks();
        permitRandom = settings.randomTicks();
        permitWorlds = settings.parallelWorlds();
        clocks.setEnabled(clockPolicy());
        reason = eligibility();
    }
    public boolean belongsTo(MinecraftServer current) { return current == server && !closed.get(); }
    public SaveTimings saveTimings(MinecraftServer current) {
        return belongsTo(current) && Thread.currentThread() == server.getRunningThread() ? saveTimings : null;
    }
    private boolean mayEnterTick(MinecraftServer current) {
        return belongsTo(current) && Thread.currentThread() == server.getRunningThread()
                && !startingTick && !changingMode && !dimensions.batchActive();
    }
    public void beforeTick(MinecraftServer current) { beforeTick(current, null); }
    public void beforeTick(MinecraftServer current, LoginPacer logins) {
        // A synchronous completion can re-enter START before the next queue has spent its budget.
        if (!mayEnterTick(current)) return;
        startingTick = true;
        try {
            saveTimings.tickBoundary();
            long now = System.nanoTime();
            health.start(now);
            cpu.sample(now);
            destinations.tick();
            blockPages.tick();
            tickIndex.tick();
            paceAutosave();
            players.tick();
            entityJobs.tick();
            blockJobs.tick();
            campfires.drain();
            merges.drain();
            furnaces.drain();
            // Include late work from the last valid tick, not its idle time.
            if (clockPolicy()) clocks.drainAdaptive(health.lastWorkNanos() > 50_000_000L
                    || System.nanoTime() - now >= 40_000_000L);
            tasks.drain(parallelTasks);
            if (logins != null && logins.enabled() && !closed.get()) logins.tick();
        } finally {
            startingTick = false;
        }
    }
    public void afterTick(MinecraftServer current) {
        if (mayEnterTick(current)) health.end(System.nanoTime());
    }
    public List<String> cpu() {
        if (Thread.currentThread() != server.getRunningThread()) throw new IllegalStateException("Not the server thread");
        return List.of("CPU visible=" + Runtime.getRuntime().availableProcessors() + " regionLimit=" + regions.width()
                        + " (logical cores, JVM includes all pools)", cpu.describe(5), cpu.describe(60));
    }
    public long healthMark() {
        if (Thread.currentThread() != server.getRunningThread()) throw new IllegalStateException("Not the server thread");
        return health.mark();
    }
    public Optional<TickHealth.Window> healthSince(long cursor) {
        if (Thread.currentThread() != server.getRunningThread()) throw new IllegalStateException("Not the server thread");
        return health.since(cursor);
    }
    public List<String> health() {
        if (Thread.currentThread() != server.getRunningThread()) throw new IllegalStateException("Not the server thread");
        return List.of(health.window(100).describe(), health.window(TickHealth.HISTORY).describe());
    }
    private String eligibility() {
        if (closed.get() || !enabled) return "disabled";
        if (!permitWorlds) return "off";
        if (Runtime.getRuntime().availableProcessors() < 2) return "single-core";
        if (!compatibility.allows(DIMENSIONS)) return "unreviewed-mods";
        return "parallel";
    }
    public boolean canTickDimensions(MinecraftServer current, ServerLevel[] levels) {
        if (server != current || !enabled || !permitWorlds || !compatibility.allows(DIMENSIONS) || closed.get()) return false;
        if (Runtime.getRuntime().availableProcessors() < 2) return false;
        // Commands can synchronously mutate any dimension. Built-in player
        // score criteria write into a shared, non-concurrent scoreboard.
        if (current.isCommandBlockEnabled()) {
            reason = "command-blocks";
            return false;
        }
        var scoreboard = current.getScoreboard();
        if (!scoreboard.getPlayerTeams().isEmpty()) {
            reason = "scoreboard-teams";
            return false;
        }
        for (var objective : scoreboard.getObjectives()) {
            if (objective.getCriteria() != ObjectiveCriteria.DUMMY) {
                reason = "scoreboard-criteria";
                return false;
            }
        }
        if (levels.length < 2 || levels.length > 3 || levels[0] != current.overworld()) {
            reason = "level-layout";
            return false;
        }
        if (!current.isRunning() || current.isStopped() || current.getProfiler() != InactiveProfiler.INSTANCE
                || Thread.currentThread() != current.getRunningThread() || dimensions.batchActive()
                || DimensionTicks.isParallel() || profiling()) {
            reason = "profiling-or-lifecycle";
            return false;
        }
        for (int i = 0; i < levels.length; i++) {
            ServerLevel level = levels[i];
            var type = level.dimension();
            if ((i != 0 && type != Level.NETHER && type != Level.END) || level.getClass() != ServerLevel.class
                    || owners.get(level.getBlockTicks()) != level || owners.get(level.getFluidTicks()) != level) {
                reason = "custom-level";
                return false;
            }
            if (((LevelOwnerAccess) level).regionforge$getLevelThread() != current.getRunningThread()
                    || ((ChunkOwnerAccess) level.getChunkSource()).regionforge$getChunkThread() != current.getRunningThread()) {
                reason = "foreign-thread-owner";
                return false;
            }
            for (int j = 0; j < i; j++) if (level == levels[j]) { reason = "duplicate-level"; return false; }
        }
        reason = "parallel";
        return true;
    }

    public boolean parallelReads() {
        return enabled && settings.chunkReads() && regions.width() > 1 && !closed.get() && ChunkReads.hooksReady();
    }
    public boolean clockPolicy() {
        return enabled && settings.independentTasks() && regions.width() > 1 && !closed.get();
    }
    public List<String> clockStatus() {
        List<String> lines = new ArrayList<>();
        lines.add("Live regions (last 60s, connected cells share a root)");
        lines.addAll(activity.lines(8));
        lines.add("Independent RegionForge clocks enabled=" + clockPolicy() + " " + clocks.status()
                + " cadence=independent-simulation");
        for (var timing : clocks.timings(8)) {
            var view = timing.view();
            var key = view.key();
            lines.add(String.format(Locale.ROOT,
                    "%s cell=[%d,%d] ticks=%d queued=%d busy=%s lastMS=%.3f maxMS=%.3f"
                    + " cellTPS=%.2f cellMSPT=%.3f cellSamples=%d cellWindowMS=%.3f cellWarmup=%s"
                    + " cellActive=%s cellBusyMS=%.3f cellParked=%s cellWaitMS=%.3f cellDraining=%s",
                    key.dimension().location(), key.x(), key.z(), view.ticks(), view.queued(), view.running(),
                    view.workNanos() / 1e6, view.longestNanos() / 1e6,
                    timing.tps(), timing.mspt(), timing.samples(), timing.windowNanos() / 1e6,
                    timing.live() && timing.tps() < 0, timing.live(), timing.inFlightNanos() / 1e6,
                    timing.parked(), timing.waitingNanos() / 1e6, view.draining()));
        }
        return lines;
    }
    public boolean regionsEnabled() {
        return enabled && regions.width() > 1 && tickQueuesAvailable();
    }
    private boolean tickQueuesAvailable() {
        return settings.scheduledTicks() && preparationHealthy && !closed.get();
    }
    public boolean tracksTickQueues() {
        if (regionsEnabled()) return true;
        // A vanilla drain can consume a saved head even without a parallel preparation batch.
        if (!settings.enabled() || !tickQueuesAvailable() || !stockModSet || !compatibility.allows(SCHEDULED)
                || changingMode || !server.isRunning() || server.isStopped()) return false;
        // One region worker still allows dimension owners. Stage checks the exact tick list.
        return enabled || (Thread.currentThread() == server.getRunningThread() && mode.equals("off")
                && !DimensionTicks.isParallel());
    }
    boolean tracksUnpreparedQueues() {
        return tracksTickQueues() && stockModSet && compatibility.allows(SCHEDULED);
    }
    // Command snapshot only. Actual drains also check ownership, queue identity and quota.
    String unpreparedQueueGuard() {
        if (tracksUnpreparedQueues()) return "open";
        if (!settings.enabled()) return "enabled=false";
        if (!settings.scheduledTicks()) return "scheduled-ticks=false";
        if (!stockModSet) return "non-stock-mod-set";
        if (!compatibility.allows(SCHEDULED)) return "mod-review";
        if (!preparationHealthy) return "preparation-disabled";
        return "runtime-guard";
    }
    private static boolean profiling() {
        return ((TimeTrackerAccess) TimeTracker.BLOCK_ENTITY_UPDATE).regionforge$tracking()
                || ((TimeTrackerAccess) TimeTracker.ENTITY_UPDATE).regionforge$tracking();
    }
    public boolean machinePolicy() {
        // A vanilla block entity can still have a replaced ticker or a mod's
        // HEAD injection, even during cooldown. Detached clocks have their own gates.
        return stockModSet && enabled && permitMachines && compatibility.allows(MACHINES)
                && regions.width() > 1 && !closed.get();
    }
    boolean furnacePolicy() {
        return permitMachines && settings.independentFurnaces() && clockPolicy() && compatibility.allows(FURNACES);
    }
    boolean campfirePolicy() {
        return permitMachines && settings.campfireClocks() && clockPolicy() && compatibility.allows(CAMPFIRES);
    }
    private boolean hopperPolicy() {
        return machinePolicy() && settings.hopperTransfers() && compatibility.allows(HOPPERS);
    }
    public boolean watchDelta() {
        return vanillaTracking && permitDelta && enabled && !closed.get();
    }
    public void recordWatch(int changed, int skipped) {
        if (changed == 0) watchStayed.increment();
        else {
            watchShifted.increment();
            watchChanged.add(changed);
        }
        watchSkipped.add(skipped);
    }
    public boolean centerFirst() {
        return vanillaTracking && permitCenterFirst && enabled && !closed.get();
    }
    public void recordTransfer(int count) {
        orderedTransfers.increment();
        orderedChunks.add(count);
    }
    public boolean fastPackets() {
        return permitFastPackets && vanillaTracking && enabled && !closed.get();
    }
    public void recordPacket(int size) {
        fastPackets.increment();
        fastPacketBytes.add(size);
    }
    public boolean sectionQueries() {
        return vanillaTracking && permitSections && enabled && !closed.get();
    }
    public void sectionQuery() { sectionQueries.increment(); }
    public boolean goalFilter() {
        return vanillaTracking && permitGoalFilter && enabled && !closed.get();
    }
    public boolean storedHeights() {
        return vanillaTracking && permitStoredHeights && enabled && !closed.get() && heights.healthy();
    }
    public boolean prepareCounts() {
        return settings.prepareCounts() && paletteCounts() && parallelReads() && preparedSections.healthy();
    }
    private boolean keepArrivals() {
        return vanillaTracking && enabled && permitArrivals && !closed.get() && destinations.arrivalsHealthy();
    }
    public void observeArrival(ServerLevel level,net.minecraft.world.level.ChunkPos pos) {
        if (Thread.currentThread()!=server.getRunningThread() || !keepArrivals() || DimensionTicks.isParallel()
                || level.getClass()!=ServerLevel.class || level.getServer()!=server || server.isStopped()) return;
        destinations.arriving(level,pos);
    }
    public String arrivalsStatus() {
        if (Thread.currentThread()!=server.getRunningThread()) throw new IllegalStateException("Not the server thread");
        return destinations.arrivalsStatus()+" active="+keepArrivals();
    }

    public boolean acceptsFlush(net.minecraft.world.level.chunk.storage.RegionFileStorage storage) {
        return Thread.currentThread()==server.getRunningThread() && parallelFlush()
                && ChunkFlush.matches(storage,worldPath);
    }
    public boolean parallelFlush() {
        return vanillaTracking && permitFlush && enabled && !closed.get() && writers.healthy();
    }
    public String writerStatus() {
        return "flush active="+parallelFlush()+" "+writers.status();
    }
    private boolean pacing() {
        return enabled && permitPacing && vanillaTracking && !closed.get() && savePacer.healthy();
    }
    private void paceAutosave() {
        if (!pacing()) return;
        ServerLevel level=server.overworld();
        boolean eligible=level!=null && level.getClass()==ServerLevel.class && worldSaves.owns(level)
                && !level.noSave() && server.isRunning() && !DimensionTicks.isParallel()
                && server.getProfiler()==InactiveProfiler.INSTANCE && !profiling();
        try {
            savePacer.tick(server.getTickCount(),eligible?worldSaves:null);
        } catch (RuntimeException ex) {
            RegionForge.LOG.error("Pre-saving disabled. The normal checkpoint will handle outstanding chunks.",ex);
        }
    }
    public String autosaveStatus() {
        if (Thread.currentThread()!=server.getRunningThread()) throw new IllegalStateException("Not the server thread");
        return "autosave active="+pacing()+" paused="+server.overworld().noSave()+" saveTick="+server.getTickCount()+" "+savePacer.status();
    }
    public boolean packUniformSections() {
        return vanillaTracking && permitUniformWrites && enabled && !closed.get()
                && Thread.currentThread()==server.getRunningThread();
    }
    public boolean packMixedSections() {
        return vanillaTracking && permitMixedWrites && enabled && !closed.get()
                && Thread.currentThread()==server.getRunningThread();
    }
    public void convertedSection() { convertedSections++; }
    public void compactedSection() { compactedSections++; }
    public void packedSection(boolean uniform) {
        if (uniform) uniformWrites++; else mixedWrites++;
    }
    public String packingStatus() {
        return "packing active="+packUniformSections()+" uniform="+uniformWrites+" mixed="+mixedWrites
                +" encoding="+packMixedSections()+" converted="+convertedSections+" compacted="+compactedSections;
    }

    public boolean paletteCounts() {
        return vanillaTracking && permitPaletteCounts && enabled && !closed.get() && sectionCounters.healthy();
    }
    public boolean drySections() {
        return vanillaTracking && permitDrySection && enabled && !closed.get() && dryCheck.healthy();
    }
    public StartupCheck dryCheck() { return dryCheck; }
    public void dryHit(boolean regional,int blocks) {
        dryVolumes.increment();
        dryBlocks.add(blocks);
        if (regional) dryRegional.increment();
    }
    public void dryFallback() { dryFallback.increment(); }
    public boolean movementLookup() {
        return vanillaTracking && permitMovement && enabled && !closed.get() && movementCheck.healthy();
    }
    public boolean movementBorderEnabled() {
        return settings.borderSearch() && movementBorderCheck.healthy();
    }
    public StartupCheck movementCheck(boolean border) { return border ? movementBorderCheck : movementCheck; }
    public void movementFast(boolean border, boolean regional, boolean empty) {
        movementFast.increment();
        if (border) movementBorder.increment();
        if (regional) movementRegional.increment();
        if (empty) movementEmpty.increment();
    }
    public void movementFallback() { movementFallback.increment(); }
    public boolean supportLookup() {
        return vanillaTracking && permitSupport && enabled && !closed.get() && supportCheck.healthy();
    }
    public boolean supportBorderEnabled() {
        return settings.borderSearch() && supportBorderCheck.healthy();
    }
    public StartupCheck supportCheck(boolean border) { return border ? supportBorderCheck : supportCheck; }
    public void supportFast(boolean border, boolean regional) {
        supportFast.increment();
        if (border) supportBorder.increment();
        if (regional) supportRegional.increment();
    }
    public void supportFallback() { supportFallback.increment(); }
    public boolean emptyFluidFinish() {
        return vanillaTracking && permitDry && enabled && !closed.get();
    }
    public void recordDryFinish(boolean region) {
        dryFinishes.increment();
        if (region) regionalDry.increment();
    }
    public boolean walkNeighbours() {
        return vanillaTracking && permitWalk && enabled && !closed.get() && walkWitness.healthy();
    }
    public StartupCheck walkWitness() { return walkWitness; }
    public void walkFast(boolean region, boolean vertical) {
        walkFast.increment();
        if (region) walkRegional.increment();
        if (vertical) walkVertical.increment();
    }
    public void walkFallback() { walkFallback.increment(); }
    public boolean spawnTables() {
        return vanillaTracking && permitSpawnTables && enabled && !closed.get() && tableCheck.healthy();
    }
    public StartupCheck tableCheck() { return tableCheck; }
    public void reusedSpawnTable(boolean filled) {
        reusedTables.increment();
        if(filled)nonemptyTables.increment();
    }
    public boolean localCapScan() {
        return vanillaTracking && permitLocalCaps && enabled && !closed.get() && localCapCheck.healthy();
    }
    public StartupCheck localCapCheck() { return localCapCheck; }
    public void recordLocalCap(boolean allowed) {
        (allowed?capAllowed:capDenied).increment();
        if(Thread.currentThread()!=server.getRunningThread())capWorker.increment();
    }
    public boolean spawnFilter() {
        return vanillaTracking && permitSpawnFilter && enabled && !closed.get();
    }
    public void spawnBuild() { spawnBuilds.increment(); }
    public void spawnQuery(boolean any, int excluded) {
        (any ? spawnAny : spawnLists).increment();
        if (excluded > 0) spawnExcluded.add(excluded);
    }
    public void goalQuery(int excluded) { goalQueries.increment(); goalExcluded.add(excluded); }
    public boolean dataIndexPolicy() {
        return vanillaTracking && permitDataIndex && enabled && !closed.get();
    }
    public void indexedEntry() { indexedEntries.increment(); }
    public boolean trackingPolicy() {
        return vanillaTracking && permitTracking && enabled && !closed.get();
    }
    public boolean trackingWindow() {
        return settings.trackingWindow() && trackingPolicy()
                && Thread.currentThread() == server.getRunningThread() && !DimensionTicks.isParallel();
    }
    public void trackingBuild() { trackingBuilds.increment(); }
    public void trackingVisit(int skipped) { trackingVisits.increment(); trackingSkips.add(skipped); }
    public void trackingAbsent() { absentTracking.increment(); }
    public void trackingEmpty() { emptyTracking.increment(); }
    public void trackingMounted() { mountedTracking.increment(); }
    public boolean entityPolicy() {
        return enabled && permitActors && compatibility.allows(ENTITIES) && regions.width() > 1
                && !closed.get() && ActorTicks.hooksReady();
    }
    DispatchTuner dispatch(ServerLevel level) { return dispatch.get(level); }
    private String dispatchStatus(boolean open) {
        long ss=0, ps=0, sc=0, pc=0, sr=0, pr=0;
        for (var tuner : dispatch.values()) {
            var s=tuner.stats();
            ss+=s.serialSamples(); ps+=s.parallelSamples();
            sc+=s.serialChoices(); pc+=s.parallelChoices();
            sr+=s.serialRuns(); pr+=s.parallelRuns();
        }
        return "adaptiveDispatch=" + (open && entityPolicy() && !dispatch.isEmpty())
                + " serialSamples=" + ss + " parallelSamples=" + ps
                + " serialChoices=" + sc + " parallelChoices=" + pc
                + " serialRuns=" + sr + " parallelRuns=" + pr;
    }
    public boolean canTickEntities(ServerLevel level) {
        return entityPolicy() && canRunLive(level);
    }
    private boolean callbackPolicy() {
        return enabled && permitCallbacks && settings.scheduledTicks() && compatibility.allows(SCHEDULED) && regions.width() > 1 && !closed.get();
    }
    public boolean canTickRandom(ServerLevel world) {
        return permitRandom && compatibility.allows(RANDOM) && canRunLive(world);
    }
    void recordRandom(LivePhase phase, int batches, int groups) {
        randomBatches.add(batches);
        randomGroups.add(groups);
        randomCalls.add(phase.handoffs());
        cropTicks.add(phase.crops());
        soilTicks.add(phase.soil());
        grassTicks.add(phase.grass());
        randomPeak.accumulateAndGet(phase.peak(), Math::max);
    }
    public ServerLevel callbackOwner(LevelTicks<?> ticks) {
        if (!callbackPolicy()) return null;
        var level = owners.get(ticks);
        return level != null && canRunLive(level) ? level : null;
    }
    public void recordCallbacks(LivePhase phase, int count) {
        callbackBatches.increment();
        callbackGroups.add(count);
        callbackCalls.add(phase.handoffs());
        blockCallbacks.add(phase.blocks());
        circuitCallbacks.add(phase.circuits());
        fluidCallbacks.add(phase.fluids());
        callbackPeak.accumulateAndGet(phase.peak(), Math::max);
    }
    private String liveGuard() {
        if (!enabled || closed.get()) return "disabled";
        // callbackPolicy requires both settings. If all live work is switched
        // off, there is no pending review to report, even on an empty server.
        if (!permitActors && !(permitCallbacks && settings.scheduledTicks()) && !permitRandom
                && !(permitMachines && settings.hopperTransfers())) return "off";
        if (regions.width() < 2) return "single-worker";
        if (!entityPolicy() && !callbackPolicy() && !(permitRandom && compatibility.allows(RANDOM))
                && !hopperPolicy()) return "unreviewed-mods";
        if (server.isCommandBlockEnabled()) return "command-blocks";
        if (profiling() || server.getProfiler() != InactiveProfiler.INSTANCE) return "profiling";
        var board = server.getScoreboard();
        if (!board.getPlayerTeams().isEmpty()) return "scoreboard-teams";
        for (var objective : board.getObjectives()) if (objective.getCriteria() != ObjectiveCriteria.DUMMY) return "scoreboard-criteria";
        return compatibility.allows(ENTITIES) && compatibility.allows(SCHEDULED) && compatibility.allows(RANDOM)
                && compatibility.allows(MACHINES) && compatibility.allows(HOPPERS) ? "open" : "partial";
    }
    private static boolean liveAllowed(String rule) { return rule.equals("open") || rule.equals("partial"); }
    private boolean canRunLive(ServerLevel level) {
        return level.getClass() == ServerLevel.class && ownsTicks(level.getBlockTicks())
                && level.getProfiler() == InactiveProfiler.INSTANCE && liveAllowed(liveGuard());
    }
    void recordChunkLookups(long hits, long misses) {
        if (hits > 0) chunkHits.add(hits);
        if (misses > 0) chunkMisses.add(misses);
    }
    void recordActors(long batches, long groupCount, LivePhase phase) {
        actorBatches.add(batches);
        actorGroups.add(groupCount);
        animalTicks.add(phase.animals());
        itemTicks.add(phase.items());
        fallingTicks.add(phase.falling());
        orbTicks.add(phase.orbs());
        ownerActors.add(phase.ownerActors());
        villagerTicks.add(phase.villagers());
        poiCalls.add(phase.poiCalls());
        retryDraws.add(phase.retryDraws());
        distanceHits.add(phase.distanceHits());
        settledReads.add(phase.settledReads());
        pendingReads.add(phase.pendingReads());
        actorHandoffs.add(phase.handoffs());
        actorRounds.add(phase.ownerRounds());
        actorBatchPeak.accumulateAndGet(phase.ownerBatchPeak(),Math::max);
        actorPeak.accumulateAndGet(phase.peak(), Math::max);
    }
    public boolean canBatchMachines(ServerLevel level, int tickers) {
        return tickers >= settings.minMachines() && machinePolicy() && ownsTicks(level.getBlockTicks())
                && level.getProfiler() == InactiveProfiler.INSTANCE && !profiling();
    }
    boolean canTransfer(ServerLevel level) {
        return hopperPolicy() && canRunLive(level);
    }
    void recordTransfers(LivePhase phase, int groups) {
        hopperBatches.increment();
        hopperPeak.accumulateAndGet(phase.peak(), Math::max);
        hopperTicks.add(phase.hoppers());
        hopperTransfers.add(phase.transfers());
        hopperCalls.add(phase.handoffs());
        hopperBuffered.add(phase.deferredChanges());
        recordMachines((int) phase.hoppers(), groups);
    }
    public boolean canClockMachine(ServerLevel level) {
        return level.getClass() == ServerLevel.class && ownsTicks(level.getBlockTicks())
                && level.getProfiler() == InactiveProfiler.INSTANCE && !profiling();
    }
    record Gates(String mode, String dimensionGuard, String liveGuard, boolean profiling,
                 boolean vanillaEligibleAtStartup, int randomTickSpeed, Set<Compatibility.Feature> eligible) {}

    /** Use the existing predicates without starting a batch, acquiring a
     * ticket or calling canTickDimensions (which changes the last decision). */
    Gates gates(ServerLevel level) {
        if (Thread.currentThread() != server.getRunningThread()) throw new IllegalStateException("Not the server thread");
        var eligible = EnumSet.noneOf(Compatibility.Feature.class);
        if (reason.equals("parallel") && eligibility().equals("parallel")) eligible.add(DIMENSIONS);
        if (canTickEntities(level)) eligible.add(ENTITIES);
        if (callbackOwner(level.getBlockTicks()) == level) eligible.add(SCHEDULED);
        // RandomBatchMixin also checks the dimension's game rule before starting a batch.
        int randomSpeed = level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING);
        if (randomSpeed > 0 && canTickRandom(level)) eligible.add(RANDOM);
        if (canBatchMachines(level, settings.minMachines())) eligible.add(MACHINES);
        if (canTransfer(level)) eligible.add(HOPPERS);
        if (furnacePolicy() && canClockMachine(level)) eligible.add(FURNACES);
        if (campfirePolicy() && canClockMachine(level)) eligible.add(CAMPFIRES);
        return new Gates(mode, reason, liveGuard(), profiling() || level.getProfiler() != InactiveProfiler.INSTANCE,
                vanillaTracking, randomSpeed, Set.copyOf(eligible));
    }
    public void recordMachines(int size, int groupCount) {
        machines.add(size);
        machineBatches.increment();
        groups.add(groupCount);
    }
    ServerLevel tickLevel(LevelTicks<?> tickList) { return owners.get(tickList); }

    public boolean ownsTicks(LevelTicks<?> tickList) {
        ServerLevel level = owners.get(tickList);
        if (level == null) return false;
        if (DimensionTicks.isParallel()) return level == DimensionTicks.owner();
        return Thread.currentThread() == server.getRunningThread();
    }
    public void recordTicks(LevelTicks<?> owner, long count, int groupCount) {
        if (owners.get(owner).getBlockTicks() == owner) blocks.add(count);
        else fluids.add(count);
        groups.add(groupCount);
    }
    public void disablePreparation(RuntimeException ex) {
        preparationHealthy = false;
        RegionForge.LOG.error("Regional queue preparation disabled. Original tick queues retained.", ex);
    }
    // An owner-side completion listener can synchronously dispatch commands.
    // It may inspect the server, but cannot reopen clocks halfway through off.
    private volatile boolean changingMode;
    private long modeRejected;

    public void switchMode(String mode) {
        if (!trySwitchMode(mode)) throw new IllegalStateException("Mode change during dimension batch, another change or shutdown");
    }
    public boolean trySwitchMode(String mode) {
        if (Thread.currentThread() != server.getRunningThread()) throw new IllegalStateException("Not the server thread");
        if (changingMode || closed.get() || dimensions.batchActive()) {
            modeRejected++;
            return false;
        }
        changingMode = true;
        try {
            applyMode(mode);
            return true;
        } finally {
            changingMode = false;
        }
    }
    private void applyMode(String mode) {
        switch (mode) {
            case "off" -> { enabled = false; permitWorlds = false; permitMachines = false; }
            case "safe" -> { enabled = settings.enabled(); permitWorlds = false; permitMachines = false; }
            case "auto" -> { enabled = settings.enabled(); permitWorlds = settings.parallelWorlds(); permitMachines = settings.machineTicks(); }
            default -> throw new IllegalArgumentException(mode);
        }
        this.mode = mode;
        permitArrivals = mode.equals("auto") && settings.arrivalHolds();
        if (!permitArrivals || !enabled) destinations.clearArrivals();
        destinations.setEnabled(enabled);
        blockPages.setEnabled(enabled && vanillaTracking && mode.equals("auto") && settings.blockPages());
        permitTracking = mode.equals("auto") && settings.fastTracking();
        permitDataIndex = mode.equals("auto") && settings.entityDataIndex();
        permitGoalFilter = mode.equals("auto") && settings.goalPlayerFilter();
        permitSpawnTables = mode.equals("auto") && settings.spawnTables();
        permitLocalCaps = mode.equals("auto") && settings.localCaps();
        permitSpawnFilter = mode.equals("auto") && settings.spawnCandidates();
        permitWalk = mode.equals("auto") && settings.walkNeighbours();
        permitDry = mode.equals("auto") && settings.emptyFluidFinish();
        permitSupport = mode.equals("auto") && settings.supportLookup();
        permitMovement = mode.equals("auto") && settings.movementScan();
        permitDrySection = mode.equals("auto") && settings.drySectionScan();
        permitPaletteCounts = mode.equals("auto") && settings.paletteCounts();
        permitUniformWrites = mode.equals("auto") && settings.uniformSectionWrites();
        permitMixedWrites = mode.equals("auto") && settings.mixedSectionWrites();
        permitFlush = mode.equals("auto") && settings.parallelFlush();
        permitPacing = mode.equals("auto") && settings.paceSaves();
        if (!pacing()) savePacer.discard();
        preparedSections.setEnabled(prepareCounts());
        permitStoredHeights = mode.equals("auto") && settings.skipStoredHeights();
        permitSections = mode.equals("auto") && settings.sectionQueries();
        permitFastPackets = mode.equals("auto") && settings.fastPackets();
        permitCenterFirst = mode.equals("auto") && settings.centerFirst();
        permitDelta = mode.equals("auto") && settings.chunkDelta();
        permitActors = mode.equals("auto") && settings.entityTicks();
        permitCallbacks = mode.equals("auto") && settings.scheduledCallbacks();
        permitRandom = mode.equals("auto") && settings.randomTicks();
        tickIndex.setEnabled(enabled && vanillaTracking && permitRandom && settings.randomIndex());
        if (!permitActors) {
            merges.invalidate();
            dispatch.values().forEach(DispatchTuner::clear);
        }
        if (!permitMachines) furnaces.invalidate();
        if (!permitMachines) campfires.invalidate();
        // Stop admission and invalidate detached work first. A completion
        // triggered by any subsequent cleanup must see the clocks stopped.
        clocks.setEnabled(clockPolicy());
        if (!clockPolicy()) { players.clear(); entityJobs.clear(); blockJobs.clear(); }
        reason = eligibility();
    }
    public List<String> status() {
        var stats = regions.stats();
        List<String> result = new ArrayList<>();
        var guard = liveGuard();
        boolean open = liveAllowed(guard);
        result.add("changingMode=" + changingMode + " modeRejected=" + modeRejected);
        result.add("compatProfile=" + compatibility.profile() + " furnacePolicy=" + furnacePolicy()
                + " campfirePolicy=" + campfirePolicy());
        result.add("RegionForge enabled=" + enabled + " dimensions=" + reason + " regions=" + regionsEnabled()
                + " workers=" + settings.workers() + " cellChunks=" + settings.cellChunks() + " machines=" + machinePolicy());
        result.add("regionBatches=" + stats.batches() + " groups=" + groups.sum() + " regionPeak=" + stats.peak()
                + " blockTicks=" + blocks.sum() + " fluidTicks=" + fluids.sum() + " errors=" + stats.failures());
        result.add(dimensions.status());
        result.add("machineBatches=" + (machineBatches.sum() + furnaces.batches()) + " machineTicks=" + (machines.sum() + furnaces.applied())
                + " joinedMachineTicks=" + machines.sum());
        result.add(furnaces.status());
        result.add("parallelHoppers=" + (hopperPolicy() && open)
                + " hopperBatches=" + hopperBatches.sum() + " hopperTicks=" + hopperTicks.sum()
                + " hopperTransfers=" + hopperTransfers.sum() + " hopperPeak=" + hopperPeak.get()
                + " hopperOwnerCalls=" + hopperCalls.sum() + " hopperBuffered=" + hopperBuffered.sum());
        result.add("liveGuard=" + guard + " scheduledCallbacks=" + (callbackPolicy() && open) + " callbackBatches=" + callbackBatches.sum()
                + " callbackGroups=" + callbackGroups.sum() + " callbackPeak=" + callbackPeak.get()
                + " blockCallbacks=" + blockCallbacks.sum() + " fluidCallbacks=" + fluidCallbacks.sum()
                + " circuitCallbacks=" + circuitCallbacks.sum()
                + " callbackOwnerCalls=" + callbackCalls.sum());
        result.add("randomTicks=" + (permitRandom && compatibility.allows(RANDOM) && open) + " randomBatches=" + randomBatches.sum()
                + " randomGroups=" + randomGroups.sum() + " randomPeak=" + randomPeak.get()
                + " cropTicks=" + cropTicks.sum() + " soilTicks=" + soilTicks.sum() + " grassTicks=" + grassTicks.sum()
                + " randomOwnerCalls=" + randomCalls.sum());
        result.add("leaseChunkHits=" + chunkHits.sum() + " leaseChunkMisses=" + chunkMisses.sum());
        result.add("watchDelta=" + watchDelta() + " watchStayed=" + watchStayed.sum()
                + " watchShifted=" + watchShifted.sum() + " watchChanged=" + watchChanged.sum()
                + " watchSkipped=" + watchSkipped.sum());
        result.add("centerFirst=" + centerFirst() + " orderedTransfers=" + orderedTransfers.sum() + " orderedChunks=" + orderedChunks.sum());
        result.add("fastPacketCompression=" + fastPackets() + " fastPackets=" + fastPackets.sum() + " fastPacketBytes=" + fastPacketBytes.sum());
        result.add("smallSectionQueries=" + sectionQueries() + " sectionQueries=" + sectionQueries.sum());
        result.add(sectionCounters.status(paletteCounts()));
        result.add(preparedSections.status(prepareCounts()));
        result.add(heights.status(storedHeights()));
        result.add("drySections=" + drySections() + " dryChecked=" + dryCheck.checked()
                + " dryHealthy=" + dryCheck.healthy() + " dryVolumes=" + dryVolumes.sum()
                + " dryRegional=" + dryRegional.sum() + " dryBlocks=" + dryBlocks.sum()
                + " dryFallback=" + dryFallback.sum());
        result.add("borderSearch=" + ((movementLookup() && movementBorderEnabled())
                || (supportLookup() && supportBorderEnabled()))
                + " movementBorder=" + movementBorder.sum() + " supportBorder=" + supportBorder.sum()
                + " movementBorderVerified=" + movementBorderCheck.checked()
                + " supportBorderVerified=" + supportBorderCheck.checked()
                + " movementBorderHealthy=" + movementBorderCheck.healthy()
                + " supportBorderHealthy=" + supportBorderCheck.healthy());
        result.add("movementLookup=" + movementLookup() + " movementVerified=" + movementCheck.checked()
                + " movementHealthy=" + movementCheck.healthy() + " movementFast=" + movementFast.sum()
                + " movementRegional=" + movementRegional.sum() + " movementEmpty=" + movementEmpty.sum()
                + " movementFallback=" + movementFallback.sum());
        result.add("supportLookup=" + supportLookup() + " supportVerified=" + supportCheck.checked()
                + " supportHealthy=" + supportCheck.healthy() + " supportFast=" + supportFast.sum()
                + " supportRegional=" + supportRegional.sum() + " supportFallback=" + supportFallback.sum());
        result.add("fluidFinish=" + emptyFluidFinish() + " dryFinishes=" + dryFinishes.sum()
                + " regionalDry=" + regionalDry.sum());
        result.add("walkNeighbours=" + walkNeighbours() + " walkVerified=" + walkWitness.checked()
                + " walkHealthy=" + walkWitness.healthy() + " walkFast=" + walkFast.sum()
                + " walkRegional=" + walkRegional.sum() + " walkFallback=" + walkFallback.sum()
                + " walkVertical=" + walkVertical.sum());
        result.add("spawnTables=" + spawnTables() + " tableVerified=" + tableCheck.checked()
                + " tableHealthy=" + tableCheck.healthy() + " tableReused=" + reusedTables.sum()
                + " tableNonempty=" + nonemptyTables.sum());
        result.add("localCaps=" + localCapScan() + " capVerified=" + localCapCheck.checked()
                + " capHealthy=" + localCapCheck.healthy() + " capAllowed=" + capAllowed.sum()
                + " capDenied=" + capDenied.sum() + " capWorker=" + capWorker.sum());
        result.add("spawnFilter=" + spawnFilter() + " spawnBuilds=" + spawnBuilds.sum()
                + " spawnAny=" + spawnAny.sum() + " spawnLists=" + spawnLists.sum() + " spawnExcluded=" + spawnExcluded.sum());
        result.add("goalPlayerFilter=" + goalFilter() + " goalQueries=" + goalQueries.sum() + " goalExcluded=" + goalExcluded.sum());
        result.add("entityDataIndex=" + dataIndexPolicy() + " indexedEntries=" + indexedEntries.sum());
        result.add("fastTracking=" + trackingPolicy() + " trackingEmpty=" + emptyTracking.sum()
                + " trackingMounted=" + mountedTracking.sum() + " trackingAbsent=" + absentTracking.sum()
                + " trackingWindow=" + trackingWindow() + " trackingBuilds=" + trackingBuilds.sum()
                + " trackingVisits=" + trackingVisits.sum() + " trackingSkips=" + trackingSkips.sum());
        result.add("entities=" + (entityPolicy() && open) + " entityBatches=" + actorBatches.sum() + " entityGroups=" + actorGroups.sum()
                + " entityPeak=" + actorPeak.get() + " animalTicks=" + animalTicks.sum() + " itemTicks=" + itemTicks.sum()
                + " fallingTicks=" + fallingTicks.sum() + " orbTicks=" + orbTicks.sum()
                + " ownerActors=" + ownerActors.sum() + " ownerCalls=" + actorHandoffs.sum()
                + " ownerBatching=" + settings.ownerBatching() + " ownerRounds=" + actorRounds.sum()
                + " ownerBatchPeak=" + actorBatchPeak.get());
        result.add("actorHooks=" + ActorTicks.hooksReady() + " dropHooks=" + ActorTicks.dropHooksReady()
                + " pathHooks=" + ActorTicks.pathHooksReady(stockModSet));
        result.add(dispatchStatus(open));
        result.add("idleVillagers=" + (entityPolicy() && open && settings.idleVillagers() && ActorTicks.livingHooksReady(stockModSet))
                + " villagerTicks=" + villagerTicks.sum()
                + " poiRetryDraws=" + retryDraws.sum() + " poiOwnerCalls=" + poiCalls.sum() + " poiDistanceHits=" + distanceHits.sum()
                + " poiSettledReads=" + settledReads.sum() + " poiPendingReads=" + pendingReads.sum());
        result.add(tasks.status());
        result.add("independent=" + clockPolicy() + " " + clocks.status());
        if (Thread.currentThread() == server.getRunningThread()) {
            result.add(players.status());
            result.add(entityJobs.status());
            result.add(blockJobs.status());
            result.add(blockPages.status());
            result.add(saveTimings.status());
        }
        result.add(merges.status());
        result.add(campfires.status());
        result.add("parallelReads=" + parallelReads() + " " + decoders.status());
        result.add(writerStatus());
        result.add(autosaveStatus());
        result.add(tickIndex.status());
        if (Thread.currentThread() == server.getRunningThread()) {
            long[] times = Arrays.stream(server.tickTimes).filter(t -> t > 0).sorted().toArray();
            if (times.length > 0) {
                double avg = Arrays.stream(times).average().orElse(0) / 1e6;
                result.add(String.format(Locale.ROOT,
                        "lastTicks=%d meanMSPT=%.3f p50=%.3f p95=%.3f p99=%.3f max=%.3f",
                        times.length, avg, quantile(times, 50), quantile(times, 95), quantile(times, 99),
                        times[times.length - 1] / 1e6));
            }
        }
        var untrusted = compatibility.blocked(DIMENSIONS);
        if (!untrusted.isEmpty()) result.add("Dimension guard: " + untrusted.size() + " unreviewed mod(s): "
                + String.join(", ", untrusted.stream().limit(12).toList()) + (untrusted.size() > 12 ? " ..." : ""));
        return result;
    }
    private static double quantile(long[] sorted, int percentile) {
        return sorted[(sorted.length * percentile + 99) / 100 - 1] / 1e6;
    }
    /** Only the original server owner may request a durable flush after ticks stop. */
    public record FinalWrites(MinecraftServer server,java.nio.file.Path world,FlushGroup pool) {
        public boolean accepts(net.minecraft.world.level.chunk.storage.RegionFileStorage storage) {
            return Thread.currentThread()==server.getRunningThread() && pool.healthy()
                    && ChunkFlush.matches(storage,world);
        }
    }
    @Override public void close() { stopWorkers(false); }
    public FinalWrites stopForSave() {
        return stopWorkers(Thread.currentThread()==server.getRunningThread() && parallelFlush());
    }
    private FinalWrites stopWorkers(boolean retain) {
        if (!closed.compareAndSet(false,true)) return null;
        boolean handedOff=false;
        try {
            closeSimulation();
            if (!retain || !clocks.terminated() || !writers.healthy()) return null;
            var result=new FinalWrites(server,worldPath,writers);
            handedOff=true;
            return result;
        } finally {
            if (!handedOff) writers.close();
        }
    }
    private void closeSimulation() {
        handoffs.stop();
        handoffs.clear();
        destinations.close();
        blockPages.setEnabled(false);
        tickIndex.setEnabled(false);
        savePacer.discard();
        preparedSections.setEnabled(false);
        // Disable the entire wave before any synchronous shutdown listener
        // can stall the owner, including ordinary mailbox completions.
        clocks.setEnabled(false);
        tasks.close();
        players.clear();
        entityJobs.clear();
        blockJobs.clear();
        merges.invalidate();
        furnaces.invalidate();
        campfires.invalidate();
        clocks.close();
        if (!clocks.terminated()) RegionForge.LOG.warn("A detached mod task ignored shutdown. All of its commits were cancelled.");
        decoders.close();
        dimensions.close();
        regions.close();
    }
}

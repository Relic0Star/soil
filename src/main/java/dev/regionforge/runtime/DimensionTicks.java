package dev.regionforge.runtime;

import dev.regionforge.core.BarrierPool;
import dev.regionforge.mixin.*;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.Util;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.fml.util.thread.SidedThreadGroups;

import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/**
 * One exclusive writer per dimension for the duration of ServerLevel.tick.
 * The server thread keeps the overworld. The start gate protects the global
 * clock and scheduled functions, the end gate protects packets and saving.
 */
public final class DimensionTicks implements AutoCloseable {
    private static final ThreadLocal<Slot> OWNER = new ThreadLocal<>();
    private static volatile boolean parallel;
    // Server thread only. Forge PRE callbacks run after admission but before workers own their levels.
    private boolean batchActive;
    private final MinecraftServer server;
    private final BarrierPool workers;
    private final LongAdder transferred = new LongAdder();
    private final LongAdder batches = new LongAdder();
    private final AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();
    private final Map<String, Long> ticks = new TreeMap<>();

    private static final class Slot {
        final ServerLevel level;
        final CountDownLatch clock;
        final boolean primary;
        final List<Transfer> transfers = new ArrayList<>();
        long nanos;

        Slot(ServerLevel level, CountDownLatch clock, boolean primary) {
            this.level = level;
            this.clock = clock;
            this.primary = primary;
        }
        void awaitClock() {
            boolean interrupted = false;
            for (;;) {
                try { clock.await(); break; }
                catch (InterruptedException ex) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
    private record Transfer(Entity entity, ServerLevel destination) {}

    public DimensionTicks(MinecraftServer server, int count) {
        this.server = server;
        this.workers = new BarrierPool("RegionForge-Dimension", count, SidedThreadGroups.SERVER);
    }
    public static boolean isParallel() { return parallel; }
    boolean batchActive() { return batchActive; }
    public static ServerLevel owner() {
        Slot slot = OWNER.get();
        return slot == null ? null : slot.level;
    }
    public static void clockAdvanced(ServerLevel world) {
        Slot slot = OWNER.get();
        if (slot != null && slot.primary && slot.level == world) slot.clock.countDown();
    }
    public static boolean deferPortal(Entity entity, ServerLevel destination) {
        Slot slot = OWNER.get();
        if (slot == null || destination == null || slot.level == destination || slot.clock.getCount() != 0) return false;
        if (entity.level() != slot.level) throw new IllegalStateException("Cross-owner portal request");
        slot.transfers.add(new Transfer(entity, destination));
        return true;
    }
    public static void checkAccess(ServerChunkCache target, int x, int z) {
        Slot slot = OWNER.get();
        if (slot != null && slot.clock.getCount() == 0 && slot.level.getChunkSource() != target) {
            throw new IllegalStateException("RegionForge: synchronous cross-dimension chunk access " +
                    slot.level.dimension().location() + " -> " + target.level.dimension().location() +
                    " [" + x + "," + z + "]. Set parallel-dimensions=off before restarting. " +
                    "The active tick cannot safely be replayed.");
        }
    }
    public void tick(ServerLevel[] levels, BooleanSupplier haveTime, long deadline, Consumer<ServerLevel> sync,
                     Map<ResourceKey<Level>, long[]> timings) {
        final int tick = server.getTickCount();
        var gate = new CountDownLatch(1);
        List<Slot> all = new ArrayList<>(levels.length);
        batchActive = true;
        try {
            for (ServerLevel level : levels) {
                if (tick % 20 == 0) sync.accept(level);
                ForgeEventFactory.onPreLevelTick(level, haveTime);
                all.add(new Slot(level, gate, level == server.overworld()));
            }
            var primary = all.get(0);
            boolean timeLeft = haveTime.getAsBoolean();
            parallel = true;
            workers.run(all.subList(1, all.size()), slot -> {
                slot.awaitClock();
                // Do not delegate MinecraftServer's queue/profiler checks off-thread.
                runLevel(slot, () -> timeLeft && Util.getMillis() < deadline);
            }, () -> {
                try { runLevel(primary, haveTime); }
                finally { gate.countDown(); } // an exception before tickTime must not strand workers
            });
        } finally {
            parallel = false;
            batchActive = false;
        }
        Set<Entity> moved = null;
        for (var slot : all) {
            for (var p : slot.transfers) {
                if (moved == null) moved = Collections.newSetFromMap(new IdentityHashMap<>());
                if (!p.entity().isRemoved() && p.entity().level() == slot.level && moved.add(p.entity())) {
                    if (p.entity().changeDimension(p.destination()) != null) transferred.increment();
                }
            }
        }
        for (var slot : all) {
            ForgeEventFactory.onPostLevelTick(slot.level, haveTime);
            timings.computeIfAbsent(slot.level.dimension(), k -> new long[100])[Math.floorMod(tick, 100)] = slot.nanos;
            ticks.merge(slot.level.dimension().location().toString(), 1L, Long::sum);
        }
        batches.increment();
    }

    private void runLevel(Slot slot, BooleanSupplier haveTime) {
        var level = slot.level;
        var levelAccess = (LevelOwnerAccess) level;
        var chunkAccess = (ChunkOwnerAccess) level.getChunkSource();
        Thread originalLevel = levelAccess.regionforge$getLevelThread();
        Thread originalChunks = chunkAccess.regionforge$getChunkThread();
        Thread current = Thread.currentThread();
        OWNER.set(slot);
        long begin = System.nanoTime();
        peak.accumulateAndGet(active.incrementAndGet(), Math::max);
        try {
            if (!slot.primary) {
                levelAccess.regionforge$setLevelThread(current);
                chunkAccess.regionforge$setChunkThread(current);
            }
            level.tick(haveTime);
        } catch (Throwable ex) {
            var report = CrashReport.forThrowable(ex, "Ticking dimension " + level.dimension().location() + " with RegionForge");
            level.fillReportDetails(report);
            throw new ReportedException(report);
        } finally {
            if (!slot.primary) {
                chunkAccess.regionforge$setChunkThread(originalChunks);
                levelAccess.regionforge$setLevelThread(originalLevel);
            }
            slot.nanos = System.nanoTime() - begin;
            active.decrementAndGet();
            OWNER.remove();
        }
    }

    public long cpuNanos() { return workers.cpuNanos(); }
    public String status() {
        return "worldBatches=" + batches.sum() + " worldPeak=" + peak.get() + " workerTicks=" + workers.stats().tasks()
                + " portals=" + transferred.sum() + " levelTicks=" + ticks;
    }
    @Override public void close() { workers.close(); }
}

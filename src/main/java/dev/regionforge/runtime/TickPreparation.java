package dev.regionforge.runtime;

import dev.regionforge.core.*;
import dev.regionforge.mixin.ChunkTicksAccess;
import net.minecraft.world.ticks.*;
import java.util.*;

/**
 * Each chunk owns a private priority queue. Only copies are touched off-thread.
 * The original level owner remains the only writer to the live queue, position
 * set and global tick budget. No block or fluid method is called on a copy.
 */
public final class TickPreparation<T> {
    private record Source<T>(int x, int z, ChunkTicksAccess<T> access, PriorityQueue<ScheduledTick<T>> queue) {}
    private record Slice<T>(ChunkTicksAccess<T> access, PreparedQueue<ScheduledTick<T>> queue) {}
    private final List<Slice<T>> installed = new ArrayList<>();

    public static <T> TickPreparation<T> stage(Engine engine, LevelTicks<T> owner,
                                             Queue<LevelChunkTicks<T>> chunks, long time, int limit) {
        if (!engine.ownsTicks(owner) || limit < engine.settings.minBatch()) return null;
        int size = 0;
        RegionPlan<Source<T>> plan = null;
        Set<LevelChunkTicks<T>> seen = null;
        for (LevelChunkTicks<T> chunk : chunks) {
            if (chunk.getClass() != LevelChunkTicks.class) return null;
            @SuppressWarnings("unchecked") var access = (ChunkTicksAccess<T>) (Object) chunk;
            var raw = access.regionforge$getQueue();
            // Replacing another mod's queue could break its invariants.
            if (raw.getClass() != PriorityQueue.class) return null;
            var queue = (PriorityQueue<ScheduledTick<T>>) raw;
            if (queue.comparator() != ScheduledTick.DRAIN_ORDER) return null;
            // Count even small queues, which still consume the global budget.
            limit -= queue.size();
            if (limit < 0) return null;
            if (queue.size() < engine.settings.minQueueSize()) continue;
            var head = queue.peek();
            if (head == null || head.triggerTick() > time) continue;
            if (seen == null) {
                seen = Collections.newSetFromMap(new IdentityHashMap<>());
                plan = new RegionPlan<>(engine.settings.cellChunks());
            }
            if (!seen.add(chunk)) return null;
            int x = head.pos().getX() >> 4, z = head.pos().getZ() >> 4;
            plan.add(x, z, queue.size(), new Source<>(x, z, access, queue));
            size += queue.size();
        }
        if (plan == null || size < engine.settings.minBatch()) return null;
        var groups = plan.seal();
        if (groups.size() < 2) return null;
        // Copy on the level owner. Jobs hold no live world or container references.
        var snapshots = new ArrayList<List<PreparedQueue.Work<ScheduledTick<T>>>>(groups.size());
        var slices = new ArrayList<Slice<T>>();
        for (var g : groups) {
            var list = new ArrayList<PreparedQueue.Work<ScheduledTick<T>>>(g.items().size());
            for (var source : g.items()) {
                var copy = new PreparedQueue<>(source.queue());
                slices.add(new Slice<>(source.access(), copy));
                list.add(copy.work());
            }
            snapshots.add(list);
        }
        try {
            engine.regions.run(snapshots, group -> {
                for (var snapshot : group) snapshot.prepare(tick -> tick.triggerTick() <= time);
            });
        } catch (RuntimeException ex) {
            engine.disablePreparation(ex);
            return null; // No live queue has been modified.
        }
        var result = new TickPreparation<T>();
        long count = 0;
        for (var slice : slices) {
            count += slice.queue().prepared();
            slice.access().regionforge$setQueue(slice.queue());
            result.installed.add(slice);
        }
        engine.recordTicks(owner, count, groups.size());
        return result;
    }
    public void restore() {
        for (var slice : installed) {
            if (slice.access().regionforge$getQueue() == slice.queue()) {
                slice.access().regionforge$setQueue(slice.queue().release());
            }
        }
    }
}

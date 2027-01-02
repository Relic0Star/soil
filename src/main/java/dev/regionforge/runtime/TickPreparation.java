package dev.regionforge.runtime;

import dev.regionforge.core.*;
import dev.regionforge.mixin.ChunkTicksAccess;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.ticks.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;

/**
 * Each chunk owns a private priority queue. Only copies are touched off-thread.
 * The original level owner remains the only writer to the live queue, position
 * set and global tick budget. No block or fluid method is called on a copy.
 */
public final class TickPreparation<T> {
    private record Source<T>(ChunkTicksAccess<T> access, PriorityQueue<ScheduledTick<T>> queue,
                             ScheduledTick<T> head, int size) {
        String change() {
            if (access.regionforge$getQueue() != queue) return "source-replaced";
            if (queue.size() != size) return "source-size-changed";
            return queue.peek() != head ? "source-head-changed" : null;
        }
    }
    private record Slice<T>(Source<T> source, PreparedQueue<ScheduledTick<T>> queue) {}
    private record Unprepared<T>(ChunkTicksAccess<T> access, Queue<ScheduledTick<T>> queue,
                                 ScheduledTick<T> head, Unprepared<T> next) {}
    private final List<Slice<T>> installed;
    private Unprepared<T> unprepared;
    private final ServerLevel level;
    private final LevelTicks<T> owner;
    private final OperationAudit.Window audit;

    private TickPreparation(Engine engine, LevelTicks<T> owner, int size) {
        installed = size == 0 ? List.of() : new ArrayList<>(size);
        this.level = engine.tickLevel(owner);
        this.owner = owner;
        this.audit = engine.operations.current();
    }

    private void record(String reason) {
        if (audit != null) OperationHooks.queue(audit, level, owner, reason);
    }

    private static <T> TickPreparation<T> decline(Engine engine, LevelTicks<T> owner, String reason) {
        var window = engine.operations.current();
        if (window != null) OperationHooks.queue(window, engine.tickLevel(owner), owner, reason);
        return null;
    }

    public static <T> TickPreparation<T> stage(Engine engine, LevelTicks<T> owner,
                                             Queue<LevelChunkTicks<T>> chunks, long time, int limit) {
        if (limit <= 0 || !engine.ownsTicks(owner)) return null;
        var result = engine.regionsEnabled() && chunks.size() >= 2 && limit >= engine.settings.minBatch()
                ? prepare(engine, owner, chunks, time, limit) : null;
        if (result != null && result.installed.size() == chunks.size()) return result;
        if (!engine.tracksUnpreparedQueues()) return result;

        // Small waves and owner-only drains can consume ticks without installing a prepared heap.
        // Remember one due head per untouched vanilla container, never one entry per tick.
        for (var chunk : chunks) {
            if (chunk.getClass() != LevelChunkTicks.class) continue;
            @SuppressWarnings("unchecked") var access = (ChunkTicksAccess<T>) (Object) chunk;
            var queue = PreparedQueue.stockHeap(access.regionforge$getQueue(), ScheduledTick.DRAIN_ORDER);
            if (queue == null) continue;
            var head = queue.peek();
            if (head == null || head.triggerTick() > time) continue;
            if (result == null) result = new TickPreparation<>(engine, owner, 0);
            result.unprepared = new Unprepared<>(access, queue, head, result.unprepared);
        }
        return result;
    }

    private static <T> TickPreparation<T> prepare(Engine engine, LevelTicks<T> owner,
                                                  Queue<LevelChunkTicks<T>> chunks, long time, int limit) {
        int size = 0;
        List<Source<T>> sources = null;
        Set<Object> seen = null;
        for (LevelChunkTicks<T> chunk : chunks) {
            if (chunk.getClass() != LevelChunkTicks.class) return decline(engine, owner, "custom-container");
            @SuppressWarnings("unchecked") var access = (ChunkTicksAccess<T>) (Object) chunk;
            // Replacing another mod's queue could break its invariants.
            var raw = access.regionforge$getQueue();
            var queue = PreparedQueue.stockHeap(raw, ScheduledTick.DRAIN_ORDER);
            if (queue == null) return decline(engine, owner,
                    raw != null && raw.getClass() == PriorityQueue.class ? "custom-order" : "custom-heap");
            // Count even small queues, which still consume the global budget.
            int count = queue.size();
            limit -= count;
            if (limit < 0) return null;
            if (count < engine.settings.minQueueSize()) continue;
            var head = queue.peek();
            if (head == null || head.triggerTick() > time) continue;
            if (sources == null) {
                seen = Collections.newSetFromMap(new IdentityHashMap<>());
                sources = new ArrayList<>();
            }
            // A shared backing heap cannot be replaced by two independent copies.
            if (!seen.add(chunk) || !seen.add(queue)) return decline(engine, owner, "shared-source");
            sources.add(new Source<>(access, queue, head, count));
            size += count;
        }
        if (sources == null || sources.size() < 2 || size < engine.settings.minBatch()) return null;
        // Adjacent chunks only conflict during live callbacks. Each worker
        // here owns a private heap, with no access to its chunk or level.
        if (sources.size() > engine.regions.width())
            sources.sort((a, b) -> Integer.compare(b.size(), a.size()));
        var snapshots = new ArrayList<PreparedQueue.Work<ScheduledTick<T>>>(sources.size());
        var result = new TickPreparation<T>(engine, owner, sources.size());
        for (var source : sources) {
            var copy = new PreparedQueue<>(source.queue());
            result.installed.add(new Slice<>(source, copy));
            snapshots.add(copy.work());
        }
        try {
            engine.regions.run(snapshots, snapshot -> snapshot.prepare(tick -> tick.triggerTick() <= time));
        } catch (RuntimeException ex) {
            engine.disablePreparation(ex);
            return null; // No live queue has been modified.
        }
        // Validate the whole wave on its owner before publishing even the first prepared heap.
        for (var source : sources) {
            String change = source.change();
            if (change != null) {
                result.record(change);
                return null;
            }
        }
        long count = 0;
        for (var slice : result.installed) {
            count += slice.queue().prepared();
            slice.source().access().regionforge$setQueue(slice.queue());
        }
        engine.recordTicks(owner, count, snapshots.size());
        return result;
    }
    public void restore() {
        int changed = 0;
        for (int i = 0; i < installed.size(); i++) {
            var slice = installed.get(i);
            var source = slice.source();
            if (source.access().regionforge$getQueue() != slice.queue()) {
                record("heap-replaced");
                continue;
            }
            if (!slice.queue().changed()) {
                source.access().regionforge$setQueue(source.queue());
                record("untouched");
                continue;
            }
            source.access().regionforge$setQueue(slice.queue().release());
            installed.set(changed++, slice);
        }
        // A checkpoint can still contain consumed ticks when the callback changes no blocks.
        // Restore every heap before looking up any chunk. Never load or save a chunk here.
        if ((changed == 0 && unprepared == null) || level.getClass() != ServerLevel.class) return;
        var cache = level.getChunkSource();
        boolean blocks = level.getBlockTicks() == (Object) owner;
        if (cache.getClass() != ServerChunkCache.class || (!blocks && level.getFluidTicks() != (Object) owner)) return;
        for (int i = 0; i < changed; i++) {
            var slice = installed.get(i);
            var source = slice.source();
            markConsumed(cache, blocks, source.access(), slice.queue().release(), source.head());
        }
        for (var item = unprepared; item != null; item = item.next()) {
            // A quota can leave a due container entirely untouched.
            if (item.access().regionforge$getQueue() != item.queue()) record("heap-replaced");
            else if (item.queue().peek() == item.head()) record("untouched");
            else markConsumed(cache, blocks, item.access(), item.queue(), item.head());
        }
    }

    private void markConsumed(ServerChunkCache cache, boolean blocks, ChunkTicksAccess<T> access,
                              Queue<ScheduledTick<T>> queue, ScheduledTick<T> head) {
        var pos = head.pos();
        int x = pos.getX() >> 4, z = pos.getZ() >> 4;
        LevelChunk chunk;
        try { chunk = cache.getChunkNow(x, z); }
        catch (CancellationException | CompletionException unavailable) { record("chunk-unavailable"); return; }
        if (chunk == null || chunk.getClass() != LevelChunk.class || chunk.getLevel() != level
                || chunk.getPos().x != x || chunk.getPos().z != z) { record("chunk-unavailable"); return; }
        if (chunk.isUnsaved()) { record("already-dirty"); return; }
        Object ticks = blocks ? chunk.getBlockTicks() : chunk.getFluidTicks();
        if (ticks != access) { record("detached-container"); return; }
        if (access.regionforge$getQueue() != queue) { record("heap-replaced"); return; }
        chunk.setUnsaved(true);
        record("marked-dirty");
    }
}

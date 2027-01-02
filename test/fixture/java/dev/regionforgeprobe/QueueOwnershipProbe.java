package dev.regionforgeprobe;

import dev.regionforge.RegionForge;
import dev.regionforge.core.PreparedQueue;
import dev.regionforge.mixin.ChunkTicksAccess;
import dev.regionforge.runtime.TickPreparation;
import java.nio.file.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.ticks.*;

/** Exercise the real preparation barrier on detached queues. Only observe the loaded chunk. */
final class QueueOwnershipProbe {
    static int run(MinecraftServer server) {
        if (!server.isDedicatedServer() || Thread.currentThread() != server.getRunningThread()) return 0;
        var root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        if (root == null || !root.toString().matches("rf-queue-order-safe-[a-z0-9-]{1,30}")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS)) return 0;
        var level = server.overworld();
        var chunk = level.getChunkSource().getChunkNow(32, 32);
        if (chunk == null || chunk.isUnsaved()) return 0;
        var blocks = (ChunkTicksAccess<?>) chunk.getBlockTicks();
        var fluids = (ChunkTicksAccess<?>) chunk.getFluidTicks();
        var blockHeap = blocks.regionforge$getQueue();
        var fluidHeap = fluids.regionforge$getQueue();
        check(level.getBlockTicks(), Blocks.SAND);
        check(level.getFluidTicks(), Fluids.WATER);
        if (level.getChunkSource().getChunkNow(32, 32) != chunk || chunk.isUnsaved()
                || chunk.getBlockTicks() != blocks || chunk.getFluidTicks() != fluids
                || blocks.regionforge$getQueue() != blockHeap || fluids.regionforge$getQueue() != fluidHeap)
            throw new IllegalStateException("A detached tick changed the real chunk");
        System.out.println("RF_QUEUE_OWNERSHIP kinds=2 sources=3 owner=true chunkClean=true");
        return 1;
    }

    private static <T> LevelChunkTicks<T> source(T type, int x, int z) {
        var queue = new LevelChunkTicks<T>();
        for (int i = 0; i < 128; i++)
            queue.schedule(new ScheduledTick<>(type, new BlockPos(x + i % 16, 70, z + i / 16), 10, i));
        return queue;
    }

    @SuppressWarnings("unchecked")
    private static <T> ChunkTicksAccess<T> access(LevelChunkTicks<T> queue) {
        return (ChunkTicksAccess<T>) (Object) queue;
    }

    private static <T> void check(LevelTicks<T> owner, T type) {
        var engine = Objects.requireNonNull(RegionForge.engine());
        if (!engine.regionsEnabled() || !engine.ownsTicks(owner)) throw new IllegalStateException("Wrong tick owner");
        var first = source(type, 512, 512);
        var middle = source(type, 528, 512);
        var last = source(type, 512, 528);
        var all = List.of(first, middle, last);
        var a = access(first).regionforge$getQueue();
        var b = access(middle).regionforge$getQueue();
        var c = access(last).regionforge$getQueue();
        var custom = new LevelChunkTicks<T>() {
            @Override public int count() { throw new AssertionError("Read a custom tick container"); }
        };
        var foreign = new PriorityQueue<ScheduledTick<T>>(ScheduledTick.DRAIN_ORDER) {
            @Override public int size() { throw new AssertionError("Read a custom heap"); }
            @Override public Comparator<? super ScheduledTick<T>> comparator() {
                throw new AssertionError("Queried a custom heap comparator");
            }
        };
        Comparator<ScheduledTick<T>> order = (x, y) -> { throw new AssertionError("Ran a custom comparator"); };
        reject(owner, first, last, custom);
        for (var heap : List.of(foreign, new PriorityQueue<>(order), a)) {
            access(middle).regionforge$setQueue(heap);
            reject(owner, first, last, middle);
            if (access(middle).regionforge$getQueue() != heap) throw new IllegalStateException("Overwrote foreign input");
        }
        access(middle).regionforge$setQueue(b);
        for (var change : Change.values()) stale(owner, first, last, type, change);
        if (access(first).regionforge$getQueue() != a || access(last).regionforge$getQueue() != c)
            throw new IllegalStateException("Part of a stale wave was published");

        var replacement = new PriorityQueue<>(PreparedQueue.stockHeap(b, ScheduledTick.DRAIN_ORDER));
        var prepared = Objects.requireNonNull(TickPreparation.stage(engine, owner, new ArrayDeque<>(all), 10, 65536));
        try {
            for (var item : all) if (!(access(item).regionforge$getQueue() instanceof PreparedQueue<?>))
                throw new IllegalStateException("Missing prepared heap");
            if (first.poll() != a.peek()) throw new IllegalStateException("Wrong tick consumed");
            access(middle).regionforge$setQueue(replacement);
        } finally { prepared.restore(); }
        if (first.count() != 127 || first.hasScheduledTick(a.element().pos(), type)
                || access(middle).regionforge$getQueue() != replacement || access(last).regionforge$getQueue() != c)
            throw new IllegalStateException("Partial drain, late replacement or untouched source changed");
    }

    private enum Change { HEAP, SIZE, HEAD }

    private static <T> void stale(LevelTicks<T> owner, LevelChunkTicks<T> first, LevelChunkTicks<T> last,
                                  T type, Change change) {
        var middle = source(type, 528, 512);
        var original = access(middle).regionforge$getQueue();
        var replacement = new PriorityQueue<>(PreparedQueue.stockHeap(original, ScheduledTick.DRAIN_ORDER));
        var head = middle.peek();
        // The owner changes the middle source after capture, before the barrier. No concurrent game writes.
        var changing = new ArrayDeque<>(List.of(first, middle, last)) {
            @Override public Iterator<LevelChunkTicks<T>> iterator() {
                var items = super.iterator();
                return new Iterator<>() {
                    public boolean hasNext() { return items.hasNext(); }
                    public LevelChunkTicks<T> next() {
                        var item = items.next();
                        if (item == last) switch (change) {
                            case HEAP -> access(middle).regionforge$setQueue(replacement);
                            case SIZE -> middle.schedule(new ScheduledTick<>(type, new BlockPos(528, 71, 512), 11, 0));
                            case HEAD -> middle.schedule(new ScheduledTick<>(type, middle.poll().pos(), 11, 0));
                        }
                        return item;
                    }
                };
            }
        };
        var plan = TickPreparation.stage(RegionForge.engine(), owner, changing, 10, 65536);
        if (plan != null) plan.restore();
        boolean retained = access(middle).regionforge$getQueue() == (change == Change.HEAP ? replacement : original);
        if (plan != null || !retained || middle.count() != (change == Change.SIZE ? 129 : 128)
                || (middle.peek() != head) != (change == Change.HEAD)) {
            System.out.println("RF_QUEUE_STALE change=" + change + " staged=" + (plan != null) + " retained=" + retained);
            throw new IllegalStateException("Published or lost a changed source " + change);
        }
    }

    private static <T> void reject(LevelTicks<T> owner, LevelChunkTicks<T> first, LevelChunkTicks<T> last,
                                   LevelChunkTicks<T> unsupported) {
        var input = new ArrayDeque<>(List.of(first, last, unsupported));
        if (TickPreparation.stage(RegionForge.engine(), owner, input, 10, 65536) != null)
            throw new IllegalStateException("Prepared an unsupported wave");
    }
}

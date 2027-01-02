package dev.regionforgeprobe;

import dev.regionforge.core.PreparedQueue;
import dev.regionforge.mixin.ChunkTicksAccess;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.PriorityQueue;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;

/** Test-only: replace each consumed tick through vanilla's de-duplication path. */
public final class QueueReplacementProbe {
    private record Wave(Thread owner, long tick, LevelChunkTicks<?>[] queues, BitSet seen) {}
    private static volatile Wave active;
    private boolean used;

    QueueReplacementProbe() {
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener(this::commands);
        bus.addListener(this::end);
        bus.addListener((ServerStoppingEvent e) -> active = null);
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfreplace").requires(s -> s.hasPermission(4))
                .then(Commands.literal("quota").executes(c -> quota(c.getSource().getServer())))
                .then(Commands.literal("ownership").executes(c -> QueueOwnershipProbe.run(c.getSource().getServer())))
                .then(Commands.literal("arm").executes(c -> inspect(c.getSource().getServer(), true)))
                .then(Commands.literal("check").executes(c -> inspect(c.getSource().getServer(), false))));
    }

    // Exercise vanilla's real quota and de-duplication with detached containers only.
    // The level's live queues, tick limit and mod admission checks never change.
    private int quota(MinecraftServer server) {
        var root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        if (used || !server.isDedicatedServer() || server.getRunningThread() != Thread.currentThread()
                || root == null || !root.toString().matches("rf-queue-order-(off|safe)-[a-z0-9-]{1,30}")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS)) return 0;
        used = true;
        boolean prepare = root.toString().startsWith("rf-queue-order-safe-");
        var ticks = new LevelTicks<Block>(key -> true, () -> InactiveProfiler.INSTANCE);
        var left = new LevelChunkTicks<Block>();
        var right = new LevelChunkTicks<Block>();
        ticks.addContainer(new ChunkPos(0, 0), left);
        ticks.addContainer(new ChunkPos(1, 0), right);
        int[] positions = {0, 1, 2, 16, 17, 18, 19};
        for (int x : positions)
            ticks.schedule(new ScheduledTick<>(Blocks.SAND, new BlockPos(x, 70, 0), 10L, Math.min(x, 3)));
        var order = new ArrayList<Integer>();
        var owner = Thread.currentThread();
        @SuppressWarnings("unchecked") var access = (ChunkTicksAccess<Block>) (Object) right;
        int expected = 0;
        long time = 10;
        for (int limit : new int[]{3, 1, 3}) {
            var head = right.peek();
            PreparedQueue<ScheduledTick<Block>> copy = null;
            if (prepare) {
                var heap = PreparedQueue.stockHeap(access.regionforge$getQueue(), ScheduledTick.DRAIN_ORDER);
                if (heap == null) throw new IllegalStateException("Expected a restored vanilla heap");
                copy = new PreparedQueue<>(heap);
                copy.prepare(item -> item.triggerTick() <= 10L);
                access.regionforge$setQueue(copy);
            }
            ticks.tick(time++, limit, (pos, type) -> {
                if (Thread.currentThread() != owner || type != Blocks.SAND || order.contains(pos.getX()))
                    throw new IllegalStateException("Unexpected detached tick at " + pos);
                order.add(pos.getX());
            });
            if (copy != null) {
                if (copy.changed() != (expected != 0)) throw new IllegalStateException("Wrong dirty decision");
                access.regionforge$setQueue(copy.release());
            }
            if ((right.peek() == head) != (expected == 0)) throw new IllegalStateException("Unexpected quota head");
            expected += limit;
            if (order.size() != expected || left.count() != 0 || right.count() != positions.length - expected)
                throw new IllegalStateException("Wrong tick count after quota");
            for (int x : positions)
                if (ticks.hasScheduledTick(new BlockPos(x, 70, 0), Blocks.SAND) == order.contains(x))
                    throw new IllegalStateException("Wrong de-duplication state at " + x);
        }
        System.out.println("RF_QUEUE_QUOTA prepared=" + prepare + " order=" + order);
        return 1;
    }

    private int inspect(MinecraftServer server, boolean arm) {
        var root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        if (used || !server.isDedicatedServer() || server.getRunningThread() != Thread.currentThread()
                || root == null || !root.toString().matches("rf-queuereplace-[a-z0-9-]{1,30}")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS)) return 0;
        var level = server.overworld();
        var queues = new LevelChunkTicks<?>[4];
        var deadlines = new long[4];
        var now = level.getGameTime();
        var positions = new BitSet(1024);
        for (int i = 0; i < 4; i++) {
            int x = 32 + i % 2, z = 32 + i / 2;
            var chunk = level.getChunkSource().getChunkNow(x, z);
            if (chunk == null || (arm && chunk.isUnsaved())
                    || !(chunk.getBlockTicks() instanceof LevelChunkTicks<?> ticks) || ticks.count() != 256) return 0;
            queues[i] = ticks;
            for (var tick : ticks.getAll().toList()) {
                var pos = tick.pos();
                if (tick.type() != Blocks.SAND || pos.getY() != 71 || pos.getX() >> 4 != x || pos.getZ() >> 4 != z
                        || !chunk.getBlockTicks().hasScheduledTick(pos, Blocks.SAND)
                        || (deadlines[i] != 0 && deadlines[i] != tick.triggerTick())
                        || (arm ? tick.triggerTick() != now + 2 : tick.triggerTick() <= now || tick.triggerTick() > now + 240))
                    return 0;
                deadlines[i] = tick.triggerTick();
                positions.set((pos.getZ()-512)*32 + pos.getX()-512);
            }
        }
        if (positions.cardinality() != 1024) return 0;
        used = true;
        if (arm) active = new Wave(Thread.currentThread(), now, queues, new BitSet(1024));
        System.out.println("RF_REPLACE_" + (arm ? "ARMED" : "LOADED") + " tick=" + now
                + " count=1024 deadlines=" + Arrays.toString(deadlines));
        return 1;
    }

    public static <T> void polled(LevelChunkTicks<T> queue, ScheduledTick<T> old) {
        var wave = active;
        if (wave == null || old == null || Thread.currentThread() != wave.owner || old.type() != Blocks.SAND
                || old.triggerTick() != wave.tick + 2) return;
        var pos = old.pos();
        int x = pos.getX()-512, z = pos.getZ()-512;
        if (x < 0 || x >= 32 || z < 0 || z >= 32 || pos.getY() != 71
                || wave.queues[x/16 + 2*(z/16)] != queue || wave.seen.get(z*32+x)
                || !((Object) queue instanceof ChunkTicksAccess<?> access)
                || !(access.regionforge$getQueue() instanceof PreparedQueue<?>)) return;
        queue.schedule(new ScheduledTick<>(old.type(), pos, old.triggerTick()+240, old.priority(), old.subTickOrder()));
        if (queue.hasScheduledTick(pos, old.type())) wave.seen.set(z*32+x);
    }

    private void end(TickEvent.ServerTickEvent event) {
        var wave = active;
        if (wave == null || event.phase != TickEvent.Phase.END || event.getServer().overworld().getGameTime() < wave.tick+2) return;
        active = null;
        for (var queue : wave.queues) if (queue.count() != 256
                || !((Object) queue instanceof ChunkTicksAccess<?> access)
                || !(access.regionforge$getQueue() instanceof PriorityQueue<?>)
                || queue.getAll().anyMatch(t -> t.type() != Blocks.SAND || t.triggerTick() != wave.tick + 242)) {
            System.err.println("RF_REPLACE_FAILED live queue or deadline mismatch");
            return;
        }
        System.out.println("RF_REPLACE_DONE count=" + wave.seen.cardinality() + " deadline=" + (wave.tick+242));
    }
}

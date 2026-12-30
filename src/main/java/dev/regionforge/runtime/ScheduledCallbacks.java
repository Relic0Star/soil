package dev.regionforge.runtime;

import dev.regionforge.core.RegionPlan;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * A frozen, already prioritized vanilla tick wave. Whole-wave eligibility
 * avoids crossing a command, mod or other unreviewed callback.
 * Original collection and removal are still performed by LevelTicks.
 * Each group's original order is retained. Queries during a wave see only
 * callbacks that have not started, including inside synchronous owner calls.
 */
public final class ScheduledCallbacks<T> {
    public interface ProtectedGravity {}
    private record Key(BlockPos pos, Object type) {}
    private record Job<T>(Key key, T type) {}
    private final Engine engine;
    private final LivePhase phase;
    private final List<RegionPlan.Group<Job<T>>> groups;
    private final Set<Key> pending;

    private ScheduledCallbacks(Engine engine, ServerLevel level, List<RegionPlan.Group<Job<T>>> groups, Set<Key> pending,
                               String family, int size) {
        this.engine = engine;
        phase = new LivePhase(engine, level, family, size);
        this.groups = groups;
        this.pending = pending;
    }

    private static boolean circuit(Object block) {
        return block == Blocks.REPEATER || block == Blocks.REDSTONE_LAMP || block == Blocks.OBSERVER;
    }

    public static <T> ScheduledCallbacks<T> plan(Engine engine, LevelTicks<T> ticks, Queue<ScheduledTick<T>> queue) {
        if (queue.size() < engine.settings.minCallbacks() || queue.size() > 65536
                || queue.getClass() != ArrayDeque.class) return null;
        ServerLevel level = engine.callbackOwner(ticks);
        if (level == null) return null;
        boolean fluids = level.getFluidTicks() == (Object) ticks;
        boolean electrical = !fluids && engine.settings.circuits() && circuit(queue.element().type());
        if (!fluids && !electrical && !(queue.element().type() instanceof ProtectedGravity)) return null;
        int size = Math.max(4, engine.settings.cellChunks());
        var first = queue.element().pos();
        int x = Math.floorDiv(first.getX() >> 4, size), z = Math.floorDiv(first.getZ() >> 4, size);
        boolean separate = false;
        for (var tick : queue) {
            var t = tick.type();
            if (fluids ? (t != Fluids.WATER && t != Fluids.FLOWING_WATER)
                    : electrical ? !circuit(t) : !ActorTicks.stockGravity(t)) return null;
            var pos = tick.pos();
            if (Math.abs(Math.floorDiv(pos.getX() >> 4, size) - x) > 1 ||
                    Math.abs(Math.floorDiv(pos.getZ() >> 4, size) - z) > 1) separate = true;
        }
        if (!separate) return null;
        var plan = new RegionPlan<Job<T>>(size);
        Set<Key> pending = ConcurrentHashMap.newKeySet(queue.size());
        for (var tick : queue) {
            var pos = tick.pos();
            var key = new Key(pos, tick.type());
            if (!pending.add(key)) return null;
            plan.add(pos.getX() >> 4, pos.getZ() >> 4, 1, new Job<>(key, tick.type()));
        }
        var groups = plan.seal();
        String family = fluids ? "water" : electrical ? "circuits" : "gravity";
        return groups.size() > 1 ? new ScheduledCallbacks<>(engine, level, groups, pending, family, size) : null;
    }

    public boolean remaining(BlockPos pos, Object type) { return pending.contains(new Key(pos, type)); }

    public void run(BiConsumer<BlockPos,T> callback) {
        phase.run(groups, job -> {
            if (!pending.remove(job.key)) throw new IllegalStateException("Duplicate scheduled region callback");
            callback.accept(job.key.pos, job.type);
        });
        if (!pending.isEmpty()) throw new IllegalStateException("Incomplete scheduled wave");
        engine.recordCallbacks(phase, groups.size());
    }
}

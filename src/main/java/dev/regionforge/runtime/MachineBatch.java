package dev.regionforge.runtime;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.core.RegionPlan;
import dev.regionforge.mixin.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs of original vanilla ticker wrappers. Counter-only steps use a
 * simple barrier. An eligible barrel-to-barrel transfer uses a live phase
 * with exclusive owner calls for redstone and dirty notifications. A ticker
 * outside the run cannot observe a partial batch.
 */
public final class MachineBatch {
    private static final ThreadLocal<Boolean> LOCAL_TICK = new ThreadLocal<>();
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    private final Engine engine;
    private final ServerLevel level;
    private final List<TickingBlockEntity> pending = new ArrayList<>();
    private final List<BlockEntity> entities = new ArrayList<>();
    private final Set<BlockEntity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<HopperBlockEntity,HopperTransfer> routes = new IdentityHashMap<>();
    private boolean transferEnabled, hasFurnace, observing;
    private record Range(int start, int end) {}

    public MachineBatch(Engine engine, ServerLevel level) { this.engine = engine; this.level = level; }
    public boolean belongsTo(Engine current) { return engine == current; }
    public void begin() {
        transferEnabled = engine.canTransfer(level);
        observing = engine.operations.current() != null;
    }

    public static boolean forbiddenChunkLookup() { return ACTIVE.get() > 0 && LOCAL_TICK.get() != null; }

    public void accept(TickingBlockEntity ticker) {
        if (ticker instanceof WrapperAccess wrapper && wrapper.regionforge$delegate() instanceof BoundTickerAccess bound) {
            BlockEntity entity = bound.regionforge$entity();
            if (entity.getLevel() == level && localStep(entity)
                    && (!(entity instanceof AbstractFurnaceBlockEntity) || !engine.furnaces.enabled())) {
                if (entity instanceof AbstractFurnaceBlockEntity) {
                    if (!routes.isEmpty()) flush();
                    hasFurnace = true;
                }
                pending.add(ticker);
                entities.add(entity);
                return;
            }
            if (transferEnabled && entity.getLevel() == level && entity.getClass() == HopperBlockEntity.class) {
                if (hasFurnace) flush();
                var hopper = (HopperBlockEntity) entity;
                var route = HopperTransfer.capture(level, hopper);
                if (route != null) {
                    routes.put(hopper, route);
                    pending.add(ticker);
                    entities.add(hopper);
                    return;
                }
            }
        }
        flush();
        if (observing) OperationHooks.ticker(engine, level, ticker, "outside-batch");
        ticker.tick();
    }

    private static boolean localStep(BlockEntity entity) {
        Class<?> type = entity.getClass();
        if (type == HopperBlockEntity.class) return ((HopperAccess) entity).regionforge$cooldown() > 1;
        if (type != FurnaceBlockEntity.class && type != BlastFurnaceBlockEntity.class && type != SmokerBlockEntity.class) return false;
        var furnace = (FurnaceAccess) entity;
        int progress = furnace.regionforge$progress(), total = furnace.regionforge$total();
        // The first successful recipe check and every transition run on the owner.
        return furnace.regionforge$lit() > 1 && progress > 0 && total > 1 && progress < total - 1;
    }

    // Store consecutive entries from a chunk as one weighted range. A large
    // furnace array then needs a handful of graph nodes instead of thousands.
    private List<RegionPlan.Group<Range>> layout() {
        var first = entities.get(0).getBlockPos();
        int x = first.getX() >> 4, z = first.getZ() >> 4, start = 0;
        RegionPlan<Range> plan = null;
        for (int i = 1; i < entities.size(); i++) {
            var pos = entities.get(i).getBlockPos();
            int rx = pos.getX() >> 4, rz = pos.getZ() >> 4;
            if (rx == x && rz == z) continue;
            if (plan == null) plan = new RegionPlan<>(engine.settings.cellChunks());
            plan.add(x, z, i - start, new Range(start, i));
            start = i;
            x = rx;
            z = rz;
        }
        if (plan == null) return List.of();
        plan.add(x, z, entities.size() - start, new Range(start, entities.size()));
        var groups = plan.seal();
        if (groups.size() > 1) {
            // A second tick of the same object could finish a cook cycle.
            try {
                for (var entity : entities) if (!seen.add(entity)) return List.of();
            } finally { seen.clear(); }
        }
        return groups;
    }

    private void visit(Range run) {
        var scope = LivePhase.scope();
        for (int i = run.start(); i < run.end(); i++) {
            var ticker = pending.get(i);
            var hopper = (HopperBlockEntity) entities.get(i);
            var route = routes.get(hopper);
            if (scope == null) tick(ticker, "inline");
            else if (route != null && route.current()) {
                if (observing) OperationHooks.ticker(engine, level, ticker, "barrel-route");
                scope.transfer(route, ticker);
            } else if (!hopper.isRemoved() && ((HopperAccess) hopper).regionforge$cooldown() > 1) tick(ticker, "cooldown");
            else scope.perform(HOPPER_TICK, () -> tick(ticker, "revalidation"));
        }
    }

    private void tick(TickingBlockEntity ticker, String reason) {
        if (observing) OperationHooks.ticker(engine, level, ticker, reason);
        ticker.tick();
    }

    public void flush() {
        if (pending.isEmpty()) return;
        try {
            if (pending.size() >= engine.settings.minMachines()) {
                var groups = layout();
                if (groups.size() > 1) {
                    if (!routes.isEmpty()) {
                        var phase = new LivePhase(engine, level, "hoppers", engine.settings.cellChunks());
                        try { phase.run(groups, this::visit); }
                        finally {
                            // Replay every deferred notification in ticker order,
                            // before the next unreviewed ticker or a world save.
                            for (var entity : entities) {
                                var route = routes.get(entity);
                                if (route != null) route.notifyOwner();
                            }
                        }
                        engine.recordTransfers(phase, groups.size());
                        return;
                    }
                    ACTIVE.incrementAndGet();
                    try {
                        engine.regions.run(groups, group -> {
                            LOCAL_TICK.set(Boolean.TRUE);
                            try {
                                for (var run : group.items()) {
                                    for (int i = run.start(); i < run.end(); i++) tick(pending.get(i), "counter");
                                }
                            }
                            finally { LOCAL_TICK.remove(); }
                        });
                    } finally { ACTIVE.decrementAndGet(); }
                    engine.recordMachines(pending.size(), groups.size());
                    return;
                }
            }
            for (var ticker : pending)
                tick(ticker, pending.size() < engine.settings.minMachines() ? "below-threshold" : "not-separable");
        } finally {
            pending.clear();
            entities.clear();
            routes.clear();
            hasFurnace = false;
        }
    }
}

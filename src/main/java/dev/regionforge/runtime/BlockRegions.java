package dev.regionforge.runtime;

import dev.regionforge.api.EnergySnapshot;
import dev.regionforge.api.InventorySnapshot;
import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** A position alone is never permission to deliver a result to a replacement. */
public final class BlockRegions extends TargetJobs {
    private boolean reading;

    BlockRegions(Engine engine, MinecraftServer server) { super(engine,server); }

    @Override boolean configured() { return engine.settings.blockEntityClocks(); }

    private static RegionTask unloaded() {
        var ticket = new RegionMailbox.Promise();
        ticket.finish(Outcome.UNLOADED);
        return ticket.task();
    }

    public <B extends BlockEntity,S> RegionTask simulate(B target, int ticks, S initial,
            UnaryOperator<S> step, BiConsumer<B,S> commit) {
        owner();
        Objects.requireNonNull(target);
        Objects.requireNonNull(initial);
        Objects.requireNonNull(step);
        Objects.requireNonNull(commit);
        if (ticks < 1 || ticks > IndependentRegions.MAX_STEPS) throw new IllegalArgumentException("Invalid block entity steps");
        if (!enabled()) return RegionMailbox.stopped();
        long before = generation;
        var current = binding(target);
        if (generation != before) return RegionMailbox.stopped();
        if (current == null) return unloaded();
        return schedule(current,ticks,initial,step,value->commit.accept(target,value));
    }

    private Supplier<RegionMailbox.Location<ResourceKey<Level>>> binding(BlockEntity target) {
        if (!(target instanceof OperationHooks.TypedBlockEntity tracked)) return null;
        var lifetime = tracked.regionforge$lifetime();
        if (!(target.getLevel() instanceof ServerLevel level) || server.getLevel(level.dimension()) != level
                || target.isRemoved()) return null;
        var pos = target.getBlockPos().immutable();
        int x = pos.getX() >> 4, z = pos.getZ() >> 4;
        var chunk = level.getChunkSource().getChunkNow(x,z);
        if (chunk == null) return null;
        var at = new RegionMailbox.Location<>(level.dimension(),x,z);
        // Inspect the live map directly. A normal block-entity lookup can
        // instantiate a missing entry from pending NBT during validation.
        return ()->tracked.regionforge$lifetime() == lifetime
                && server.getLevel(level.dimension()) == level && target.getLevel() == level
                && !target.isRemoved() && pos.equals(target.getBlockPos())
                && level.getChunkSource().getChunkNow(x,z) == chunk
                && chunk.getBlockEntities().get(pos) == target && tracked.regionforge$lifetime() == lifetime ? at : null;
    }

    private record Frame<I,R>(I input, R output) {}
    // An absent capture means the capability disappeared. A present capture
    // with no snapshot means the inventory exceeded its serialization budget.
    private record Capture<I>(I input, Validation validate) {}

    public <B extends BlockEntity,R> RegionTask planInventory(B target, Direction face,
            Function<InventorySnapshot,R> plan, BiConsumer<B,R> commit) {
        return plan(target,open -> {
            var evidence = new InventoryBinding(target,face,open);
            if (!open.getAsBoolean() || !evidence.present()) return null;
            var snapshot = evidence.capture(open);
            if (!open.getAsBoolean() || !evidence.present()) return null;
            return new Capture<>(snapshot,live -> evidence.matches(snapshot,live));
        },plan,commit);
    }

    public <B extends BlockEntity,R> RegionTask planEnergy(B target, Direction face,
            Function<EnergySnapshot,R> plan, BiConsumer<B,R> commit) {
        return plan(target,open -> {
            var evidence = new EnergyBinding(target,face,open);
            var snapshot = evidence.capture(open);
            if (snapshot == null || !open.getAsBoolean() || !evidence.present()) return null;
            return new Capture<>(snapshot,live -> evidence.matches(snapshot,live));
        },plan,commit);
    }

    private <B extends BlockEntity,I,R> RegionTask plan(B target, Function<BooleanSupplier,Capture<I>> capture,
            Function<I,R> plan, BiConsumer<B,R> commit) {
        owner();
        if (!enabled()) return RegionMailbox.stopped();
        // All capability types share the quota and the owner reentry guard.
        if (reading || full()) return overloaded();
        long before = generation;
        reading = true;
        try {
            var current = binding(target);
            boolean bound = current != null && current.get() != null;
            if (generation != before) return RegionMailbox.stopped();
            if (!bound) return unloaded();
            // One identity check per callback boundary. Neither handler needs
            // to repeat the chunk lookup just to check cancellation or state.
            var state = target.getBlockState();
            BooleanSupplier live = () -> generation == before && enabled()
                    && target.getBlockState() == state && current.get() != null && generation == before;
            var captured = live.getAsBoolean() ? capture.apply(live) : null;
            if (generation != before || !enabled()) return RegionMailbox.stopped();
            if (captured == null) return unloaded();
            if (captured.input() == null) return overloaded();
            // The step captures only the caller's pure function. Validation
            // and the commit closure stay in the owner's job table.
            return schedule(current,1,new Frame<I,R>(captured.input(),null),
                    frame -> new Frame<>(null,Objects.requireNonNull(plan.apply(frame.input()))),
                    open -> validate(captured.validate(),() -> open.getAsBoolean() && live.getAsBoolean()
                            && open.getAsBoolean()), frame -> commit.accept(target,frame.output()));
        } catch (Throwable ex) {
            return failed(ex);
        } finally { reading = false; }
    }

    private boolean validate(Validation validation, BooleanSupplier open) {
        reading = true;
        try { return validation.valid(open); }
        finally { reading = false; }
    }

    public String status() { return describe("block","blockEntityClocks",false); }
}

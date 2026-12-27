package dev.regionforge.runtime;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

/** A position alone is never permission to deliver a result to a replacement. */
public final class BlockRegions extends TargetJobs {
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
        if (!(target.getLevel() instanceof ServerLevel level) || server.getLevel(level.dimension()) != level
                || target.isRemoved()) return unloaded();
        var pos = target.getBlockPos().immutable();
        int x = pos.getX() >> 4, z = pos.getZ() >> 4;
        var chunk = level.getChunkSource().getChunkNow(x,z);
        if (chunk == null) return unloaded();
        var at = new RegionMailbox.Location<>(level.dimension(),x,z);
        // Inspect the live map directly. A normal block-entity lookup can
        // instantiate a missing entry from pending NBT during validation.
        return schedule(()->server.getLevel(level.dimension()) == level && target.getLevel() == level
                && !target.isRemoved() && pos.equals(target.getBlockPos())
                && level.getChunkSource().getChunkNow(x,z) == chunk
                && chunk.getBlockEntities().get(pos) == target ? at : null,
                ticks,initial,step,value->commit.accept(target,value));
    }

    public String status() { return describe("block","blockEntityClocks",false); }
}

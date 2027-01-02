package dev.regionforge.runtime;

import dev.regionforge.api.RegionTask;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import dev.regionforge.mixin.EntityStateAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityInLevelCallback;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

/**
 * The owner routes a limited set of explicitly submitted, detached tasks.
 * An entity is never looked up from a worker. The resident and its pure
 * operator contain no reference to the entity, commit action or promise.
 * A UUID identifies a registry slot, never permission to target a replacement.
 */
public final class EntityRegions extends TargetJobs {
    EntityRegions(Engine engine, MinecraftServer server) { super(engine,server); }

    @Override boolean configured() { return engine.settings.entityClocks(); }

    private RegionMailbox.Location<ResourceKey<Level>> current(Entity e, UUID id, EntityInLevelCallback registration) {
        if (registration == null || registration == EntityInLevelCallback.NULL
                || !(e.level() instanceof ServerLevel level) || server.getLevel(level.dimension()) != level
                || e.isRemoved() || !e.isAlive() || !id.equals(e.getUUID()) || level.getEntity(id) != e) return null;
        var pos = e.chunkPosition();
        if (level.getChunkSource().getChunkNow(pos.x, pos.z) == null
                || ((EntityStateAccess) e).regionforge$levelCallback() != registration) return null;
        return new RegionMailbox.Location<>(level.dimension(),pos.x,pos.z);
    }

    public <S> RegionTask simulate(Entity target, int ticks, S initial, UnaryOperator<S> step, BiConsumer<Entity,S> commit) {
        owner();
        Objects.requireNonNull(target);
        Objects.requireNonNull(initial);
        Objects.requireNonNull(step);
        Objects.requireNonNull(commit);
        if (ticks < 1 || ticks > IndependentRegions.MAX_STEPS) throw new IllegalArgumentException("Invalid entity steps");
        // A player must keep the stronger connection/respawn rules, even through this generic API.
        if (target instanceof ServerPlayer p)
            return engine.players.simulate(p,ticks,initial,step,(who,value)->commit.accept(who,value));
        if (!enabled()) return RegionMailbox.stopped();
        long before = generation;
        // Section moves keep the callback. Even a same-instance rejoin installs a new one.
        var registration = ((EntityStateAccess) target).regionforge$levelCallback();
        UUID id = target.getUUID();
        if (generation != before) return RegionMailbox.stopped();
        return schedule(()->current(target,id,registration),ticks,initial,step,value->commit.accept(target,value));
    }

    public String status() { return describe("entity","entityClocks",true); }
}

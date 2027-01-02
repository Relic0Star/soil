package dev.regionforge.api;

import dev.regionforge.RegionForge;
import dev.regionforge.core.RegionMailbox;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.mixin.EntityStateAccess;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraftforge.common.util.FakePlayer;

import java.util.*;
import java.util.function.*;

/**
 * Entry points for Forge mods. submit may be called from any thread.
 *
 * At a later server tick, capture and commit run on the server thread. Compute
 * must be pure and operate on detached data only. The original submit and
 * submitEntity methods may also run inline. Independent work never runs inline.
 * Do not retain game objects in the snapshot or capture mutable state from
 * the lambda's enclosing scope. Do not block or wait for another task.
 *
 * The loaded chunk and, for entity jobs, identity and chunk membership are
 * rechecked before commit. Check any additional block or inventory predicates
 * in the commit callback. The scheduler never force-loads a chunk.
 */
public final class RegionScheduler {
    private RegionScheduler() {}

    /**
     * Schedule once after this player's resident region has advanced by ticks.
     * Call on the server thread. The delay follows this session into another
     * cell or dimension and pauses if no loaded chunk can be bound. The action
     * runs on the server thread. A disconnect or respawn invalidates the old
     * session. Pending alarms are in memory only and do not survive a restart.
     */
    public static RegionTask afterPlayer(ServerPlayer player, int ticks, Consumer<ServerPlayer> action) {
        Objects.requireNonNull(player);
        Objects.requireNonNull(action);
        var engine = RegionForge.engine();
        if (engine == null) return RegionMailbox.stopped();
        return engine.players.after(player, ticks, action);
    }

    /**
     * Run a finite simulation on the player's regional clock. Supply immutable,
     * detached initial data on the server thread. The pure step may be retried
     * after migration and must neither touch game objects nor have side effects.
     * A temporary missing chunk pauses execution. The result is delivered once
     * on the server thread to the same live player, including across dimensions.
     * Validate any inventory or gameplay predicates again in commit. A respawn
     * or disconnect invalidates the result. No state is persisted at shutdown.
     */
    public static <S> RegionTask simulatePlayer(ServerPlayer player, int ticks, S initial, UnaryOperator<S> step,
                                                BiConsumer<ServerPlayer,S> commit) {
        Objects.requireNonNull(player);
        Objects.requireNonNull(initial);
        Objects.requireNonNull(step);
        Objects.requireNonNull(commit);
        var engine = RegionForge.engine();
        if (engine == null) return RegionMailbox.stopped();
        return engine.players.simulate(player, ticks, initial, step, commit);
    }

    /**
     * Run once on the server owner when the same loaded entity has accumulated
     * the requested regional steps. Moving does not restart the delay. Unload,
     * removal or replacement ends the binding. Player targets use afterPlayer.
     * Call on the server thread; pending work does not survive a restart.
     */
    public static RegionTask afterEntity(Entity entity, int ticks, Consumer<Entity> action) {
        Objects.requireNonNull(entity);
        Objects.requireNonNull(action);
        var engine = RegionForge.engine();
        if (engine == null) return RegionMailbox.stopped();
        if (entity instanceof ServerPlayer player) return engine.players.after(player,ticks,action::accept);
        return engine.entityJobs.simulate(entity,ticks,Boolean.TRUE,UnaryOperator.identity(),
                (target,ignored)->action.accept(target));
    }

    /**
     * Follow an exact live entity instance as it moves across ownership cells.
     * Initial data and intermediate states must be immutable. Only the detached,
     * side-effect-free operator runs on regional workers. It can be retried.
     * The server owner validates the current registry entry and loaded chunk
     * before committing once. Replacement by an entity with the same UUID
     * invalidates the old work. Players retain the simulatePlayer lifecycle.
     * A mod must recheck gameplay conditions at commit. Server-thread only.
     */
    public static <S> RegionTask simulateEntity(Entity entity, int ticks, S initial, UnaryOperator<S> step,
                                               BiConsumer<Entity,S> commit) {
        Objects.requireNonNull(entity);
        Objects.requireNonNull(initial);
        Objects.requireNonNull(step);
        Objects.requireNonNull(commit);
        var engine = RegionForge.engine();
        if (engine == null) return RegionMailbox.stopped();
        return engine.entityJobs.simulate(entity,ticks,initial,step,commit);
    }

    /**
     * Schedule an owner callback on this exact loaded block entity after a
     * finite number of local clock pulses. Removing, replacing or unloading the
     * target retires the job. Server-thread only. Does not keep a chunk loaded.
     */
    public static <B extends BlockEntity> RegionTask afterBlockEntity(B target, int ticks, Consumer<B> action) {
        Objects.requireNonNull(action);
        return simulateBlockEntity(target,ticks,Boolean.TRUE,UnaryOperator.identity(),
                (current,ignored)->action.accept(current));
    }

    /**
     * Bind an immutable simulation to one loaded machine, including arbitrary
     * Forge block entities. Call on the server thread. The pure operator may
     * only use detached data. The owner rechecks dimension, chunk, position and
     * instance before delivery. Check inventory, block state and capabilities
     * again in commit. Jobs are transient and do not change the target ticker.
     */
    public static <B extends BlockEntity,S> RegionTask simulateBlockEntity(B target, int ticks, S initial,
            UnaryOperator<S> step, BiConsumer<B,S> commit) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(initial);
        Objects.requireNonNull(step);
        Objects.requireNonNull(commit);
        var engine = RegionForge.engine();
        if (engine == null) return RegionMailbox.stopped();
        return engine.blockJobs.simulate(target,ticks,initial,step,commit);
    }

    /**
     * On the server owner, snapshot a loaded block entity's item handler on
     * one explicit face. A regional clock computes a non-null, detached result.
     * Do not capture game objects or mutable state in plan. On the owner the
     * binding, block state, handler and serialized slot contents are checked
     * again immediately before delivery. An observed change retires the plan.
     * The caller must still check permissions, other inventories, energy,
     * recipes and any non-serialized state, and handle partial transfers.
     * Requires stable, side-effect-free reads and serialization. This is
     * a comparison of visible state, not an atomic transaction or revision.
     * Nothing is inserted or extracted by this API. No work survives a restart.
     */
    public static <B extends BlockEntity,R> RegionTask planInventory(B target, Direction side,
            Function<InventorySnapshot,R> plan, BiConsumer<B,R> commit) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(side);
        Objects.requireNonNull(plan);
        Objects.requireNonNull(commit);
        var engine = RegionForge.engine();
        if (engine == null) return RegionMailbox.stopped();
        return engine.blockJobs.planInventory(target,side,plan,commit);
    }

    /**
     * Read a loaded block entity's energy capability on the server owner.
     * Only the detached readings and pure plan function go to a regional
     * worker. Return a non-null immutable result and never capture live objects.
     * The owner rechecks the target, block state, sided provider and all four
     * readings before delivery. Requires stable, side-effect-free getters.
     * This method never transfers energy. The caller must check permissions,
     * other endpoints and actual accepted amounts during commit. Readings
     * cannot detect changes that were reversed between observations.
     */
    public static <B extends BlockEntity,R> RegionTask planEnergy(B target, Direction side,
            Function<EnergySnapshot,R> plan, BiConsumer<B,R> commit) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(side);
        Objects.requireNonNull(plan);
        Objects.requireNonNull(commit);
        var engine = RegionForge.engine();
        if (engine == null) return RegionMailbox.stopped();
        return engine.blockJobs.planEnergy(target,side,plan,commit);
    }

    public static <S, R> RegionTask submit(MinecraftServer server, ResourceKey<Level> dimension,
            int chunkX, int chunkZ, Function<ServerLevel, S> capture, Function<S, R> compute,
            BiConsumer<ServerLevel, R> commit) {
        Objects.requireNonNull(capture);
        Objects.requireNonNull(commit);
        return enqueue(server, dimension, null, chunkX, chunkZ,
                (level, entity) -> capture.apply(level), compute, (level, entity, value) -> commit.accept(level, value), 0, null);
    }

    public static <S, R> RegionTask submitEntity(MinecraftServer server, ResourceKey<Level> dimension,
            UUID entityId, Function<Entity, S> capture, Function<S, R> compute, BiConsumer<Entity, R> commit) {
        Objects.requireNonNull(entityId);
        Objects.requireNonNull(capture);
        Objects.requireNonNull(commit);
        return enqueue(server, dimension, entityId, 0, 0,
                (level, entity) -> capture.apply(entity), compute, (level, entity, value) -> commit.accept(entity, value), 0, null);
    }

    /** Detached computation with no per-tick join. Commit happens on a later server tick. */
    public static <S, R> RegionTask submitIndependent(MinecraftServer server, ResourceKey<Level> dimension,
            int chunkX, int chunkZ, Function<ServerLevel, S> capture, Function<S, R> compute, BiConsumer<ServerLevel, R> commit) {
        Objects.requireNonNull(capture);
        Objects.requireNonNull(commit);
        return enqueue(server, dimension, null, chunkX, chunkZ, (level, entity) -> capture.apply(level), compute,
                (level, entity, value) -> commit.accept(level, value), 1, null);
    }

    /** A late result is discarded if its entity moved to another chunk or was replaced. */
    public static <S, R> RegionTask submitIndependentEntity(MinecraftServer server, ResourceKey<Level> dimension,
            UUID entityId, Function<Entity, S> capture, Function<S, R> compute, BiConsumer<Entity, R> commit) {
        Objects.requireNonNull(capture);
        Objects.requireNonNull(commit);
        return enqueue(server, dimension, Objects.requireNonNull(entityId), 0, 0, (level, entity) -> capture.apply(entity),
                compute, (level, entity, value) -> commit.accept(entity, value), 1, null);
    }

    /** Apply one detached step per local clock pulse, then validate and commit once.
     * Each occupied cell targets 20 Hz without waiting for unrelated cells or world ticks.
     * The owner captures once, so the commit must validate any additional state it relies on.
     */
    public static <S> RegionTask simulate(MinecraftServer server, ResourceKey<Level> dimension,
            int chunkX, int chunkZ, int ticks, Function<ServerLevel, S> capture, UnaryOperator<S> step,
            BiConsumer<ServerLevel, S> commit) {
        if (ticks < 1 || ticks > IndependentRegions.MAX_STEPS) throw new IllegalArgumentException("Invalid tick count");
        Objects.requireNonNull(capture);
        Objects.requireNonNull(commit);
        return enqueue(server, dimension, null, chunkX, chunkZ, (level, entity) -> capture.apply(level), step,
                (level, entity, value) -> commit.accept(level, value), ticks, step);
    }

    @FunctionalInterface private interface Commit<R> {
        void accept(ServerLevel level, Entity entity, R result);
    }
    private static <S, R> RegionTask enqueue(MinecraftServer server, ResourceKey<Level> dimension,
            UUID entityId, int chunkX, int chunkZ, BiFunction<ServerLevel, Entity, S> capture,
            Function<S, R> compute, Commit<R> commit, int count, UnaryOperator<R> step) {
        Objects.requireNonNull(dimension);
        Objects.requireNonNull(compute);
        var engine = RegionForge.engine();
        if (engine == null || !engine.belongsTo(server)) return RegionMailbox.stopped();
        RegionMailbox.Work<ResourceKey<Level>> work = new RegionMailbox.Work<>() {
            private ServerLevel level;
            private Entity entity;
            private EntityInLevelCallback registration;
            private ServerGamePacketListenerImpl session;
            private LevelChunk chunk;
            private int x = chunkX, z = chunkZ;
            private S snapshot;
            private R result;
            private boolean started;
            private boolean currentSession(ServerPlayer player) {
                return server.getPlayerList().getPlayer(entityId) == player && player.connection == session
                        && session.player == player && session.isAcceptingMessages()
                        && session.connection.getPacketListener() == session
                        && player.connection == session && session.player == player;
            }
            private boolean sameRegistration() {
                if (registration == null || registration == EntityInLevelCallback.NULL
                        || ((EntityStateAccess) entity).regionforge$levelCallback() != registration) return false;
                if (!(entity instanceof ServerPlayer player) || player instanceof FakePlayer) return true;
                if (session == null) return server.getPlayerList().getPlayer(entityId) == null;
                if (!currentSession(player) || player.hasDisconnected()) return false;
                // A modded disconnect check can remove, move or rebind the player before returning.
                if (server.getLevel(dimension) != level || level.getChunkSource().getChunkNow(x, z) != chunk
                        || level.getEntity(entityId) != player || player.isRemoved() || !entityId.equals(player.getUUID())
                        || !currentSession(player)) return false;
                var access = (EntityStateAccess) player;
                var position = access.regionforge$rawChunkPosition();
                return access.regionforge$levelCallback() == registration && access.regionforge$rawLevel() == level
                        && position != null && position.x == x && position.z == z;
            }
            @Override public RegionMailbox.Location<ResourceKey<Level>> capture() {
                level = server.getLevel(dimension);
                if (level == null) return null;
                if (entityId != null) {
                    entity = level.getEntity(entityId);
                    if (entity == null) return null;
                    registration = ((EntityStateAccess) entity).regionforge$levelCallback();
                    if (entity.isRemoved() || entity.level() != level
                            || !entityId.equals(entity.getUUID())) return null;
                    // Bind listed players at capture. Forge fake players and unlisted NPCs use entity rules.
                    if (entity instanceof ServerPlayer player && !(player instanceof FakePlayer)
                            && server.getPlayerList().getPlayer(entityId) == player) {
                        session = player.connection;
                        if (session == null) return null;
                    }
                    x = entity.chunkPosition().x;
                    z = entity.chunkPosition().z;
                }
                chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null || (entityId != null && !sameRegistration())) return null;
                snapshot = capture.apply(level, entity);
                return new RegionMailbox.Location<>(dimension, x, z);
            }
            @Override public void compute() {
                result = started ? step.apply(result) : compute.apply(snapshot);
                snapshot = null;
                started = true;
            }
            @Override public boolean commit() {
                if (server.getLevel(dimension) != level || level.getChunkSource().getChunkNow(x, z) != chunk) return false;
                if (entityId != null && (entity.isRemoved() || entity.level() != level
                        || !entityId.equals(entity.getUUID()) || level.getEntity(entityId) != entity
                        || entity.chunkPosition().x != x || entity.chunkPosition().z != z || !sameRegistration())) return false;
                commit.accept(level, entity, result);
                return true;
            }
        };
        return count == 0 ? engine.tasks.submit(work) : engine.clocks.submit(work, count);
    }
}

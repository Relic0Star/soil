package dev.regionforge.runtime;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

/**
 * One owner-managed binding per actual online player object. The worker has
 * only a region key and immutable data. The player, connection, chunk and
 * commit action stay with the owner. A binding targets one session, not a UUID.
 */
public final class PlayerRegions {
    private static final int LIMIT = 8192, MAX_DELIVERIES = 512, MAX_SIMULATIONS = 512;
    private final Engine engine;
    private final MinecraftServer server;
    private final IdentityHashMap<ServerPlayer, Session> online = new IdentityHashMap<>();
    private final LinkedHashMap<RegionMailbox.Promise,Alarm> alarms = new LinkedHashMap<>();
    private long handovers, suspended, delivered, retired, rejected;
    private boolean clearing;
    private int simulations;
    private long simulated, simulationFailures, callbackFailures;

    private static final class Session {
        IndependentRegions<ResourceKey<Level>>.Resident<Long> clock;
        LevelChunk chunk;
        long base, revision;
        long now() { return clock == null ? base : clock.snapshot().value(); }
        void pause() {
            if (clock == null) return;
            clock.close();
            base = clock.snapshot().value();
            clock = null;
            chunk = null;
            revision++;
        }
    }
    private record Alarm(ServerPlayer player, Session session, long due,
                         RegionMailbox.Promise promise, Consumer<ServerPlayer> action,
                         IndependentRegions<ResourceKey<Level>>.Resident<?> simulation) {}

    PlayerRegions(Engine engine, MinecraftServer server) { this.engine = engine; this.server = server; }

    private void owner() {
        if (Thread.currentThread() != server.getRunningThread())
            throw new IllegalStateException("Player routing requires the server owner");
    }
    public boolean enabled() {
        return !clearing && engine.clockPolicy() && engine.settings.playerClocks();
    }
    private boolean current(ServerPlayer p) {
        return !p.isRemoved() && p.isAlive() && p.connection != null && !p.hasDisconnected()
                && server.getPlayerList().getPlayer(p.getUUID()) == p
                && server.getLevel(p.level().dimension()) == p.level();
    }

    private boolean route(ServerPlayer player, Session s) {
        var pos = player.chunkPosition();
        var level = player.serverLevel();
        var chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
        if (chunk == null) {
            if (s.clock != null) { s.pause(); suspended++; }
            return false;
        }
        // The live chunk identity was just revalidated. A player or several
        // simulations bound to this unchanged chunk need no new routing key
        // or trip through the global scheduler lock.
        if (s.chunk == chunk && s.clock != null && s.clock.snapshot().attached()) return true;
        var where = position(player);
        if (s.clock == null) {
            s.clock = engine.clocks.attach(where, s.base, n -> n + 1L).orElse(null);
            if (s.clock == null) return false;
            s.revision++;
        } else if (s.clock.move(where)) {
            handovers++;
            s.revision++;
        } else if (s.chunk != chunk) {
            // A different loaded chunk in the same ownership cell.
            s.revision++;
        }
        s.chunk = chunk;
        return true;
    }

    public RegionTask after(ServerPlayer player, int ticks, Consumer<ServerPlayer> action) {
        owner();
        Objects.requireNonNull(player);
        Objects.requireNonNull(action);
        if (ticks < 1 || ticks > IndependentRegions.MAX_STEPS) throw new IllegalArgumentException("Invalid player delay");
        if (!enabled()) return RegionMailbox.stopped();
        var promise = new RegionMailbox.Promise();
        if (alarms.size() >= LIMIT) {
            rejected++;
            promise.finish(Outcome.OVERLOADED);
        } else if (!current(player)) {
            promise.finish(Outcome.UNLOADED);
        } else {
            var session = online.computeIfAbsent(player, p -> new Session());
            if (!route(player, session)) promise.finish(Outcome.UNLOADED);
            else alarms.put(promise,new Alarm(player, session, session.now()+ticks, promise, action, null));
        }
        return promise.task();
    }

    /** Only initial and step enter a worker. The player and commit action stay with the owner. */
    public <S> RegionTask simulate(ServerPlayer player, int ticks, S initial, UnaryOperator<S> step,
                                   BiConsumer<ServerPlayer,S> commit) {
        owner();
        Objects.requireNonNull(player);
        Objects.requireNonNull(initial);
        Objects.requireNonNull(step);
        Objects.requireNonNull(commit);
        if (ticks < 1 || ticks > IndependentRegions.MAX_STEPS) throw new IllegalArgumentException("Invalid player steps");
        if (!enabled()) return RegionMailbox.stopped();
        var promise = new RegionMailbox.Promise();
        if (alarms.size() >= LIMIT || simulations >= MAX_SIMULATIONS) {
            rejected++;
            promise.finish(Outcome.OVERLOADED);
        } else if (!current(player)) {
            promise.finish(Outcome.UNLOADED);
        } else {
            var session = online.computeIfAbsent(player, p -> new Session());
            if (!route(player, session)) promise.finish(Outcome.UNLOADED);
            else {
                var job = engine.clocks.simulate(position(player), initial, step, ticks, promise).orElse(null);
                if (job == null) {
                    rejected++;
                    promise.finish(Outcome.OVERLOADED);
                } else {
                    simulations++;
                    alarms.put(promise,new Alarm(player, session, ticks, promise,
                            current -> commit.accept(current,job.snapshot().value()), job));
                }
            }
        }
        return promise.task();
    }

    private static RegionMailbox.Location<ResourceKey<Level>> position(ServerPlayer p) {
        var chunk = p.chunkPosition();
        return new RegionMailbox.Location<>(p.level().dimension(),chunk.x,chunk.z);
    }

    public void tick() {
        owner();
        if (!enabled()) { clear(); return; }
        online.entrySet().removeIf(row -> {
            if (current(row.getKey())) return false;
            row.getValue().pause();
            return true;
        });
        for (var p : server.getPlayerList().getPlayers()) {
            if (current(p)) route(p, online.computeIfAbsent(p, k -> new Session()));
        }
        if (alarms.isEmpty()) return;
        // A completion can synchronously teleport a player, schedule again,
        // disconnect or disable the engine. Never call a mod from an iterator.
        int budget = MAX_DELIVERIES;
        for (var a : List.copyOf(alarms.values())) {
            if (!enabled()) break;
            if (!alarms.containsKey(a.promise())) continue;
            var p = a.player();
            var s = a.session();
            boolean live = online.get(p) == s && current(p);
            var job = a.simulation();
            Throwable failure = null;
            if (job != null) {
                // Always service ownership, even after the callback budget is
                // exhausted. A previous callback may just have moved this player.
                if (a.promise().open() && live) {
                    var snap = job.snapshot();
                    failure = snap.failure();
                    if (failure == null) {
                        if (!route(p,s)) { job.pause(); continue; }
                        if (snap.attached()) { job.move(position(p)); continue; }
                        if (snap.ticks() != a.due()) live = false;
                    }
                } else job.close();
            } else {
                if (a.promise().open() && live && (s.clock == null || s.now() < a.due())) continue;
                if (a.promise().open() && live && !route(p,s)) continue;
            }
            if (budget == 0) continue;
            alarms.remove(a.promise());
            if (job != null) { simulations--; job.close(); }
            budget--;
            if (!a.promise().open() || !live) {
                retired++;
                a.promise().finish(Outcome.STALE);
            } else if (failure != null) {
                simulationFailures++;
                a.promise().fail(failure);
            } else {
                a.promise().deliver(() -> {
                    // Count only callbacks that actually won the claim against cancel().
                    delivered++;
                    try { a.action().accept(p); }
                    catch (RuntimeException | AssertionError | LinkageError ex) {
                        callbackFailures++;
                        throw ex;
                    }
                    if (job != null) simulated++;
                });
            }
        }
    }

    void clear() {
        owner();
        if (clearing || (online.isEmpty() && alarms.isEmpty())) return;
        clearing = true;
        try {
            for (var s : online.values()) s.pause();
            online.clear();
            var old = List.copyOf(alarms.values());
            alarms.clear();
            simulations = 0;
            for (var a : old) if (a.simulation() != null) a.simulation().close();
            for (var a : old) a.promise().finish(Outcome.STOPPED);
        } finally { clearing = false; }
    }

    public String describe(ServerPlayer p) {
        owner();
        var s = online.get(p);
        if (s == null || s.clock == null || !current(p)) return "playerClock=unbound";
        var snap = s.clock.snapshot();
        var key = snap.key();
        return "playerClock=active playerTicks=" + snap.value() + " routeVersion=" + s.revision
                + " playerWorld=" + key.dimension().location() + " playerCellX=" + key.x() + " playerCellZ=" + key.z()
                + " playerChunkX=" + s.chunk.getPos().x + " playerChunkZ=" + s.chunk.getPos().z;
    }

    public String status() {
        owner();
        var c = engine.clocks.residents();
        return "playerClocks=" + enabled() + " playerSessions=" + online.size() + " playerMoves=" + handovers
                + " playerSuspends=" + suspended + " playerTimers=" + alarms.size() + " playerDelivered=" + delivered
                + " playerSimulations=" + simulations + " playerSimulated=" + simulated + " playerSimErrors=" + simulationFailures
                + " playerCallbackErrors=" + callbackFailures
                + " playerRetired=" + retired + " playerRejected=" + rejected + " residentCount=" + c.attached()
                + " residentSteps=" + c.ticks() + " residentMoves=" + c.migrations() + " residentStale=" + c.stale()
                + " residentErrors=" + c.failed() + " residentRejected=" + c.rejected();
    }
}

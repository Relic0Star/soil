package dev.regionforge.runtime;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import dev.regionforge.mixin.EntityStateAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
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
    private long generation, handovers, suspended, delivered, retired, rejected;
    private boolean clearing, ticking;
    private int simulations;
    private long simulated, simulationFailures, callbackFailures;

    private static final class Session {
        final UUID id;
        final ServerGamePacketListenerImpl listener;
        final long boundMark;
        ServerPlayer previous;
        IndependentRegions<ResourceKey<Level>>.Resident<Long> clock;
        LevelChunk chunk;
        RegionMailbox.Location<ResourceKey<Level>> position;
        long base, revision;
        Session(ServerPlayer p, ServerGamePacketListenerImpl listener, long mark) {
            this.listener = listener;
            id = p.getUUID();
            boundMark = mark;
            previous = listener.player == p ? null : listener.player;
        }
        boolean matches(ServerPlayer p) { return id.equals(p.getUUID()) && p.connection == listener; }
        long now() { return clock == null ? base : clock.snapshot().value(); }
        void pause() {
            if (clock == null) return;
            clock.close();
            base = clock.snapshot().value();
            clock = null;
            chunk = null;
            position = null;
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
    private boolean bound(ServerPlayer p, Session s) {
        return online.get(p) == s && p.connection == s.listener;
    }
    private static boolean alive(ServerPlayer p, Session s) {
        return s.matches(p) && !p.isRemoved() && p.isAlive();
    }
    private boolean valid(ServerPlayer p, Session s) {
        return alive(p, s) && connected(p, s);
    }
    private boolean connected(ServerPlayer p, Session s) {
        // A modded hasDisconnected() can kill the player without removing it.
        if (server.getLevel(p.level().dimension()) != p.level() || p.connection != s.listener
                || p.hasDisconnected() || !p.isAlive() || p.isRemoved() || server.getPlayerList().getPlayer(s.id) != p
                || p.connection != s.listener || !s.listener.isAcceptingMessages()
                || s.listener.connection.getPacketListener() != s.listener) return false;
        if (s.listener.player == p) {
            s.previous = null;
            return true;
        }
        // Forge fires PlayerRespawnEvent before vanilla switches listener.player.
        var old = s.previous;
        return old != null && s.boundMark == engine.healthMark() && s.listener.player == old
                && old.isRemoved() && old.connection == s.listener && s.id.equals(old.getUUID())
                && p.serverLevel().getEntity(s.id) == p;
    }

    private Session acquire(ServerPlayer p, long before) {
        var listener = p.connection;
        if (listener == null || generation != before) return null;
        var old = online.get(p);
        var s = old != null && old.matches(p) ? old : new Session(p, listener, engine.healthMark());
        if (!valid(p, s) || generation != before || !enabled() || p.connection != listener) return null;
        // A nested registration may already have bound this same connection.
        var linked = online.get(p);
        if (linked != old)
            return linked != null && linked.listener == listener && linked.id.equals(s.id) ? linked : null;
        if (s != old) {
            if (old != null) old.pause();
            online.put(p, s);
        }
        return s;
    }

    private boolean route(ServerPlayer player, Session s) {
        long revision = s.revision;
        var pos = player.chunkPosition();
        var level = player.serverLevel();
        var dimension = level.dimension();
        var chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
        boolean live = bound(player, s) && alive(player, s);
        var now = live ? player.chunkPosition() : pos;
        if (!live || !bound(player, s) || !connected(player, s) || !bound(player, s) || !enabled()) {
            if (online.remove(player, s)) s.pause();
            return false;
        }
        // A lookup can move the player. Read the cached route last without calling modded getters again.
        var state = (EntityStateAccess) player;
        var end = state.regionforge$rawChunkPosition();
        boolean moved = now.x != pos.x || now.z != pos.z || end.x != pos.x || end.z != pos.z
                || state.regionforge$rawLevel() != level;
        // Reuse a live route, including one installed by a nested registration.
        if (!moved && chunk != null && s.chunk == chunk && s.clock != null && s.clock.snapshot().attached()) return true;
        if (s.revision != revision) return false;
        if (chunk == null || moved) {
            if (s.clock != null) { s.pause(); suspended++; }
            return false;
        }
        var where = new RegionMailbox.Location<>(dimension, pos.x, pos.z);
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
        s.position = where;
        return true;
    }

    private boolean full(boolean simulation) {
        return alarms.size() >= LIMIT || (simulation && simulations >= MAX_SIMULATIONS);
    }

    private Session admit(ServerPlayer player, RegionMailbox.Promise promise, boolean simulation) {
        long before = generation;
        if (!enabled() || !engine.belongsTo(player.getServer()) || generation != before) {
            promise.finish(Outcome.STOPPED);
            return null;
        }
        if (!full(simulation)) {
            var session = acquire(player, before);
            boolean routed = session != null && route(player, session);
            if (generation != before || !enabled()) {
                promise.finish(Outcome.STOPPED);
                return null;
            }
            if (!routed) {
                promise.finish(Outcome.UNLOADED);
                return null;
            }
            // A nested admission may have taken the last slot.
            if (!full(simulation)) return session;
        }
        rejected++;
        promise.finish(Outcome.OVERLOADED);
        return null;
    }

    public RegionTask after(ServerPlayer player, int ticks, Consumer<ServerPlayer> action) {
        owner();
        Objects.requireNonNull(player);
        Objects.requireNonNull(action);
        if (ticks < 1 || ticks > IndependentRegions.MAX_STEPS) throw new IllegalArgumentException("Invalid player delay");
        var promise = new RegionMailbox.Promise();
        var session = admit(player, promise, false);
        if (session != null)
            alarms.put(promise,new Alarm(player, session, session.now()+ticks, promise, action, null));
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
        var promise = new RegionMailbox.Promise();
        var session = admit(player, promise, true);
        if (session != null) {
            var job = engine.clocks.simulate(session.position, initial, step, ticks, promise).orElse(null);
            if (job == null) {
                rejected++;
                promise.finish(Outcome.OVERLOADED);
            } else {
                simulations++;
                alarms.put(promise,new Alarm(player, session, ticks, promise,
                        current -> commit.accept(current,job.snapshot().value()), job));
            }
        }
        return promise.task();
    }

    public void tick() {
        owner();
        // A listener may synchronously enter tick() again. Only the outer
        // pass owns this tick's delivery order and callback budget.
        if (ticking) return;
        ticking = true;
        try { tickOnce(); }
        finally { ticking = false; }
    }

    private void tickOnce() {
        if (!enabled()) { clear(); return; }
        long before = generation;
        // Snapshot before the first player getter. Even validation can re-enter this scheduler.
        var pending = alarms.values().toArray(Alarm[]::new);
        for (var p : online.keySet().toArray(ServerPlayer[]::new)) {
            var s = online.get(p);
            if (s != null && !valid(p, s) && online.remove(p, s)) s.pause();
            if (generation != before) return;
        }
        for (var p : List.copyOf(server.getPlayerList().getPlayers())) {
            if (generation != before) return;
            if (p.connection == null || p.connection.player != p) continue;
            var s = acquire(p, before);
            if (s != null) route(p, s);
        }
        int budget = MAX_DELIVERIES;
        for (var a : pending) {
            if (generation != before || !enabled()) return;
            if (alarms.get(a.promise()) != a) continue;
            var p = a.player();
            var s = a.session();
            boolean live = bound(p, s) && valid(p, s) && bound(p, s);
            if (generation != before) return;
            if (live && s.previous != null && a.promise().open()) continue;
            var job = a.simulation();
            Throwable failure = null;
            if (job != null) {
                // Always service ownership, even after the callback budget is
                // exhausted. A previous callback may just have moved this player.
                if (a.promise().open() && live) {
                    var snap = job.snapshot();
                    failure = snap.failure();
                    if (failure == null) {
                        if (!route(p,s)) {
                            if (bound(p, s)) { job.pause(); continue; }
                            job.close();
                            live = false;
                        } else if (snap.attached()) { job.move(s.position); continue; }
                        else if (snap.ticks() != a.due()) live = false;
                    }
                } else job.close();
            } else {
                if (a.promise().open() && live && (s.clock == null || s.now() < a.due())) continue;
                if (a.promise().open() && live && !route(p,s)) {
                    if (bound(p, s)) continue;
                    live = false;
                }
            }
            if (budget == 0 || alarms.remove(a.promise()) != a) continue;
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
                    catch (Throwable ex) {
                        RegionMailbox.rethrowFatal(ex);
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
        // Invalidate an admission even when its first getter ran before either table was populated.
        generation++;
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
        if (s == null || !enabled() || s.clock == null || !valid(p, s)
                || !bound(p, s) || s.previous != null || s.clock == null) return "playerClock=unbound";
        var snap = s.clock.snapshot();
        if (!snap.attached()) return "playerClock=unbound";
        var key = snap.key();
        return "playerClock=active playerTicks=" + snap.value() + " routeVersion=" + s.revision
                + " playerWorld=" + key.dimension().location() + " playerCellX=" + key.x() + " playerCellZ=" + key.z()
                + " playerChunkX=" + s.position.chunkX() + " playerChunkZ=" + s.position.chunkZ();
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

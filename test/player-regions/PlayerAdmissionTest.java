package dev.regionforge.runtime;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.Level;

/**
 * Standalone JDK 17 regression for the real PlayerRegions and core clocks.
 * Compile this directory separately from the game and the target-jobs stubs.
 */
public final class PlayerAdmissionTest {
    private static final int ALARMS = 8192, SIMULATIONS = 512;
    private static final String[] CASES = {
            "control", "route", "valid", "acquire", "after", "position", "maintenance", "describe",
            "after-local", "simulate-local", "after-capacity", "simulate-capacity",
            "after-uuid", "simulate-uuid", "after-foreign", "simulate-foreign",
            "after-server", "simulate-server", "after-route-position", "simulate-route-position",
            "simulation-limit", "nested-alive", "nested-lookup", "listener-player", "listener-closed",
            "listener-removed", "listener-last", "reopen", "detached",
            "after-route-closed", "simulate-route-closed", "after-route-removed", "simulate-route-removed",
            "alarm-valid", "listener-position", "delivery-stop", "respawn-rebind", "login-rebind",
            "moved-admission", "moved-delivery", "moved-tail", "listener-tail", "login-tail", "position-tail", "route-end", "world-tail",
            "disconnect-closed", "disconnect-login", "disconnect-listener", "disconnect-dead", "attach-refused"
    };

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static Outcome now(RegionTask task) {
        return task.result().toCompletableFuture().getNow(null);
    }

    private static boolean metric(String status, String field, int value) {
        return (" " + status + " ").contains(" " + field + "=" + value + " ");
    }

    private static RegionTask submit(Engine e, ServerPlayer player, boolean simulation) {
        if (simulation) return e.players.simulate(player, IndependentRegions.MAX_STEPS, 0,
                n -> n + 1, (p, n) -> e.commits++);
        return e.players.after(player, IndependentRegions.MAX_STEPS, p -> e.commits++);
    }

    private static RegionTask completedStep(Engine e) throws InterruptedException {
        return completedStep(e, e.server.player, 0, 1);
    }

    private static RegionTask completedStep(Engine e, ServerPlayer target, int initial, int sessions)
            throws InterruptedException {
        var task = e.players.simulate(target, 1, initial, n -> n + 1, (p, n) -> {
            check(p == target && p == e.server.player && p.connection.player == p
                            && n == initial + 1 && Thread.currentThread() == e.server.getRunningThread(),
                    "wrong player, value or delivery thread");
            e.commits++;
        });
        // A later member of the same cell runs after the finite step publishes, even if it
        // joins the next pulse. The owner has not yet polled the alarm table.
        var observed = new CountDownLatch(1);
        var cell = new RegionMailbox.Location<>(e.server.level.dimension(), 0, 0);
        var observer = e.clocks.simulate(cell, 0, n -> { observed.countDown(); return n; }, 1).orElseThrow();
        try {
            check(observed.await(5, TimeUnit.SECONDS), "same-cell observer did not start");
        } finally { observer.close(); }
        check(e.clocks.residents().attached() == sessions && now(task) == null && e.commits == 0,
                "expected only session clocks and an undelivered result");
        return task;
    }

    private static void lifecycle(Engine e, String name) throws InterruptedException {
        var p = e.server.player;
        var source = e.server.level.getChunkSource();
        RegionTask task = null;
        boolean control = name.equals("control");
        switch (name) {
            case "control", "route", "valid", "alarm-valid" -> {
                task = completedStep(e);
                if (name.equals("route")) source.onLookup = () -> source.onLookup = e::cycle;
                // The first isAlive after lookup can still be inside the maintenance route.
                if (name.equals("valid")) source.onLookup = () -> p.onAlive = e::cycle;
                // Arm after both maintenance alive checks, during the player list lookup.
                if (name.equals("alarm-valid"))
                    source.onLookup = () -> p.onDisconnectCheck = () -> p.onUUID = () -> p.onAlive = e::cycle;
                e.players.tick();
            }
            case "acquire", "after" -> {
                if (name.equals("acquire")) p.onAlive = e::cycle; // Both tables are empty.
                else source.onLookup = e::cycle;                  // Session registered, no clock yet.
                task = e.players.after(p, 1, ignored -> e.commits++);
            }
            case "position" -> {
                e.players.tick();
                // Reenter on the first post-lookup position read in route, even for an unchanged chunk.
                source.onLookup = () -> p.onPosition = e::cycle;
                task = submit(e, p, true);
            }
            case "maintenance" -> {
                source.onLookup = e::cycle;
                e.players.tick();
            }
            case "describe" -> {
                e.players.tick();
                p.onAlive = e::cycle;
                check(e.players.describe(p).equals("playerClock=unbound"), "described a retired session");
            }
            default -> throw new IllegalArgumentException(name);
        }
        var result = task == null ? null : now(task);
        String status = e.players.status();
        e.players.clear();
        int orphans = e.clocks.residents().attached();
        check(e.cycles == (control ? 0 : 1) && e.commits == (control ? 1 : 0)
                        && (task == null || result == (control ? Outcome.COMMITTED : Outcome.STOPPED))
                        && metric(status, "playerTimers", 0) && metric(status, "playerSimulations", 0)
                        && metric(status, "playerRetired", 0) && metric(status, "playerSessions", control ? 1 : 0)
                        && metric(status, "residentCount", control ? 1 : 0)
                        && metric(status, "playerDelivered", control ? 1 : 0) && orphans == 0,
                "result=" + result + " cycles=" + e.cycles + " commits=" + e.commits
                        + " orphansAfterClear=" + orphans + " " + status);
    }

    private static void admission(Engine e, String name, boolean simulation) {
        var host = name.equals("foreign") ? new MinecraftServer() : e.server;
        var p = host.player;
        switch (name) {
            case "local", "foreign" -> {}
            case "uuid" -> p.onUUID = () -> p.connection = null;
            case "server" -> p.onServer = e::cycle;
            case "route-closed" -> host.level.getChunkSource().onLookup = () -> p.connection.accepting = false;
            case "route-removed" -> host.level.getChunkSource().onLookup = () -> p.removed = true;
            case "route-position" -> {
                // A fresh session reads its position again after getChunkNow, before attaching a clock.
                host.level.getChunkSource().onLookup = () -> p.onPosition = e::cycle;
            }
            default -> throw new IllegalArgumentException(name);
        }
        var task = submit(e, p, simulation);
        var result = now(task);
        var status = e.players.status();
        boolean local = name.equals("local");
        int switches = name.equals("server") || name.equals("route-position") ? 1 : 0;
        boolean invalid = name.equals("uuid") || name.equals("route-closed") || name.equals("route-removed");
        if (name.equals("route-closed")) check(!p.connection.accepting, "connection hook missed");
        if (name.equals("route-removed")) check(p.isRemoved(), "removal hook missed");
        Outcome expected = local ? null : invalid ? Outcome.UNLOADED : Outcome.STOPPED;
        check(result == expected && e.cycles == switches && (!name.equals("uuid") || p.connection == null)
                        && metric(status, "playerSessions", local ? 1 : 0)
                        && metric(status, "playerTimers", local ? 1 : 0)
                        && metric(status, "playerSimulations", local && simulation ? 1 : 0)
                        && e.clocks.residents().attached() == (local ? (simulation ? 2 : 1) : 0),
                "expected=" + expected + " result=" + result + " cycles=" + e.cycles + " " + status);
        e.players.clear();
        check(now(task) == (local ? Outcome.STOPPED : expected), "cleanup changed the result");
    }

    private static void capacity(Engine e, boolean simulation, boolean simulationLimit) {
        var p = e.server.player;
        int limit = simulationLimit ? SIMULATIONS : ALARMS;
        // The alarm-limit case has 8191 simple timers sharing one session clock.
        // For the separate simulation limit, retain all 511 tickets to check both sides of clear().
        var pending = new RegionTask[simulationLimit ? limit - 1 : 0];
        for (int i = 0; i < limit - 1; i++) {
            var task = submit(e, p, simulationLimit);
            if (simulationLimit) pending[i] = task;
        }
        String before = e.players.status();
        check(metric(before, "playerTimers", limit - 1) && metric(before, "playerSimulations", pending.length)
                        && metric(before, "playerRejected", 0) && e.clocks.residents().rejected() == 0
                        && e.clocks.residents().attached() == 1 + pending.length,
                "bad prefill " + before);
        var nested = new RegionTask[1];
        Runnable register = () -> nested[0] = submit(e, p, simulationLimit);
        if (simulationLimit) {
            // Occupy the last simulation slot on the final position read in route.
            e.server.level.getChunkSource().onLookup = () -> p.onPosition = register;
        } else p.onAlive = register;
        var outer = submit(e, p, simulation);
        check(nested[0] != null, "nested registration was not exercised");
        Outcome inside = now(nested[0]), outside = now(outer);
        boolean innerWon = inside == null && outside == Outcome.OVERLOADED;
        boolean outerWon = outside == null && inside == Outcome.OVERLOADED;
        int jobs = simulationLimit ? SIMULATIONS : simulation && outerWon ? 1 : 0;
        String status = e.players.status();
        check((innerWon || outerWon) && metric(status, "playerTimers", limit)
                        && metric(status, "playerRejected", 1) && metric(status, "playerSimulations", jobs)
                        && metric(status, "playerDelivered", 0) && e.commits == 0
                        && e.clocks.residents().rejected() == 0 && e.clocks.residents().attached() == 1 + jobs,
                "inner=" + inside + " outer=" + outside + " " + status);
        for (var task : pending) check(now(task) == null, "prefilled simulation delivered before clear");
        e.players.clear();
        for (var task : pending) check(now(task) == Outcome.STOPPED, "lost prefilled simulation");
        check(now(innerWon ? nested[0] : outer) == Outcome.STOPPED
                && now(innerWon ? outer : nested[0]) == Outcome.OVERLOADED, "wrong terminal outcomes");
    }

    private static void nested(Engine e, String name) {
        var p = e.server.player;
        var inner = new RegionTask[1];
        Runnable register = () -> inner[0] = submit(e, p, false);
        if (name.equals("nested-alive")) p.onAlive = register;
        else e.server.level.getChunkSource().onLookup = register;
        var outer = submit(e, p, false);
        check(inner[0] != null, "first registration did not reenter");
        // A later owner pass must still see both alarms on the same session.
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) e.players.tick();
            var status = e.players.status();
            check(now(inner[0]) == null && now(outer) == null && metric(status, "playerTimers", 2)
                            && metric(status, "playerSessions", 1) && e.clocks.residents().attached() == 1,
                    "inner=" + now(inner[0]) + " outer=" + now(outer) + " " + status);
        }
        e.players.clear();
        check(now(inner[0]) == Outcome.STOPPED && now(outer) == Outcome.STOPPED, "lost nested alarm");
    }

    private static void duringDelivery(Engine e, String name) throws InterruptedException {
        var old = completedStep(e);
        var p = e.server.player;
        var listener = p.connection;
        var fresh = new RegionTask[1];
        Runnable change = switch (name) {
            case "listener-player" -> () -> {
                var replacement = new ServerPlayer(e.server, e.server.level);
                replacement.connection = listener;
                listener.player = replacement;
            };
            case "listener-closed" -> () -> listener.accepting = false;
            // Arm after Session.matches. The fixture's PlayerList.getPlayer reads UUID inside connected().
            case "listener-tail" -> () -> p.onAlive = () -> p.onUUID = () -> listener.accepting = false;
            case "listener-removed" -> () -> p.removed = true;
            case "listener-last" -> () -> p.onAlive = () -> p.removed = true;
            case "listener-position" -> () -> p.onPosition = () -> p.connection = null;
            case "delivery-stop" -> () -> p.onPosition = e::stop;
            case "reopen" -> () -> {
                e.cycle();
                check(now(old) == Outcome.STOPPED, "old ticket still open after restart");
                fresh[0] = submit(e, p, true);
            };
            default -> throw new IllegalArgumentException(name);
        };
        var source = e.server.level.getChunkSource();
        source.onLookup = () -> source.onLookup = change;
        e.players.tick();
        String status = e.players.status();
        if (name.equals("listener-tail")) check(!listener.accepting && p.onUUID == null, "late disconnect missed");
        check(e.commits == 0 && metric(status, "playerDelivered", 0), "late delivery " + status);
        if (name.equals("delivery-stop")) {
            check(!e.clockPolicy() && e.cycles == 0 && now(old) == Outcome.STOPPED
                            && metric(status, "playerSessions", 0) && metric(status, "playerTimers", 0)
                            && metric(status, "playerSimulations", 0) && metric(status, "playerRetired", 0)
                            && e.clocks.residents().attached() == 0, "stop during delivery " + status);
            check(now(submit(e, p, false)) == Outcome.STOPPED && now(submit(e, p, true)) == Outcome.STOPPED,
                    "stopped engine accepted new work");
        } else if (name.equals("reopen")) {
            check(e.cycles == 1 && now(old) == Outcome.STOPPED && fresh[0] != null && now(fresh[0]) == null
                            && metric(status, "playerSessions", 1) && metric(status, "playerTimers", 1)
                            && metric(status, "playerSimulations", 1) && metric(status, "playerRetired", 0)
                            && e.clocks.residents().attached() == 2, "old pass charged new work " + status);
        } else {
            if (name.equals("listener-position")) {
                check(p.connection == null && metric(status, "playerSessions", 0)
                        && e.clocks.residents().attached() == 0, "position disconnect missed " + status);
            } else {
                check(p.connection == listener && (listener.player != p || !listener.isAcceptingMessages() || p.isRemoved()),
                        "listener hook missed");
            }
            check(now(old) == Outcome.STALE && metric(status, "playerRetired", 1)
                            && metric(status, "playerTimers", 0) && metric(status, "playerSimulations", 0),
                    "old=" + now(old) + " " + status);
        }
        e.players.clear();
        if (fresh[0] != null) check(now(fresh[0]) == Outcome.STOPPED, "new ticket escaped cleanup");
    }

    private static RegionTask rebindTimer(Engine e, ServerPlayer target) {
        return e.players.after(target, 1, p -> {
            check(p == target && p == e.server.player && p.connection.player == p
                            && Thread.currentThread() == e.server.getRunningThread(),
                    "timer crossed sessions or ran off owner");
            e.commits++;
        });
    }

    // Each pair contains one timer and one already-published, unclaimed finite result.
    private static void rebindState(Engine e, int sessions, int pendingPairs, int retired, int delivered) {
        var status = e.players.status();
        check(e.cycles == 0 && e.commits == delivered
                        && metric(status, "playerSessions", sessions) && metric(status, "residentCount", sessions)
                        && metric(status, "playerTimers", 2 * pendingPairs)
                        && metric(status, "playerSimulations", pendingPairs)
                        && metric(status, "playerRetired", retired) && metric(status, "playerDelivered", delivered)
                        && metric(status, "playerSimulated", delivered / 2)
                        && metric(status, "playerRejected", 0) && metric(status, "playerSimErrors", 0)
                        && metric(status, "playerCallbackErrors", 0) && metric(status, "residentErrors", 0)
                        && metric(status, "residentRejected", 0),
                "commits=" + e.commits + " " + status);
    }

    private static void rebind(Engine e, boolean respawn) throws InterruptedException {
        var old = e.server.player;
        var oldTimer = rebindTimer(e, old);
        var oldStep = completedStep(e, old, 11, 1);
        rebindState(e, 1, 1, 0, 0);
        var next = new ServerPlayer(e.server, e.server.level);
        if (respawn) {
            old.removed = true;
            next.connection = old.connection; // Forge event precedes the listener.player handoff.
        }
        // On login keep the old object alive and its listener accepting. Only the registry
        // replacement distinguishes it from the new session in this overlap.
        e.server.player = next;
        e.server.level.registered = next;
        check(old != next && old.getUUID().equals(next.getUUID()) && old.connection.player == old
                        && old.connection.isAcceptingMessages() && old.isRemoved() == respawn
                        && (next.connection == old.connection) == respawn
                        && next.connection.player == (respawn ? old : next)
                        && e.server.getPlayerList().getPlayer(old.getUUID()) == next,
                "wrong replacement fixture");

        // No owner poll between publishing the old value and registering the new pair.
        var newTimer = rebindTimer(e, next);
        var newStep = completedStep(e, next, 41, 2);
        check(now(oldTimer) == null && now(oldStep) == null && now(newTimer) == null && now(newStep) == null,
                "a ticket settled before the first poll");
        rebindState(e, 2, 2, 0, 0);
        e.players.tick();
        check(now(oldTimer) == Outcome.STALE && now(oldStep) == Outcome.STALE, "old work escaped retirement");
        if (respawn) {
            check(next.connection.player == old && e.server.level.entityLookups > 0
                            && now(newTimer) == null && now(newStep) == null,
                    "missing world identity check or early delivery during respawn");
            rebindState(e, 1, 1, 2, 0);
            next.connection.player = next;
            e.players.tick();
        }
        check(now(newTimer) == Outcome.COMMITTED && now(newStep) == Outcome.COMMITTED,
                "replacement did not receive its own pair");
        rebindState(e, 1, 0, 2, 2);
        e.players.tick();
        rebindState(e, 1, 0, 2, 2);
        e.players.clear();
        rebindState(e, 0, 0, 2, 2);
    }

    private static void worldTail(Engine e) throws InterruptedException {
        var p = e.server.player;
        var source = e.server.level.getChunkSource();
        var other = new ServerLevel();
        var task = completedStep(e);
        // Same coordinates, but a different level after the registry check.
        source.onLookup = () -> source.onLookup = () -> p.onDisconnectCheck = () -> p.moveTo(other);
        e.players.tick();
        check(p.serverLevel() == other && e.commits == 0 && now(task) == null
                        && metric(e.players.status(), "playerSuspends", 1) && e.clocks.residents().attached() == 0,
                "committed across a world change");
        p.moveTo(e.server.level);
        e.players.tick();
        e.players.tick();
        check(now(task) == Outcome.COMMITTED && e.commits == 1 && metric(e.players.status(), "playerTimers", 0),
                "world return did not deliver once");
        e.players.clear();
    }

    private static void routeEnd(Engine e) throws InterruptedException {
        var p = e.server.player;
        var source = e.server.level.getChunkSource();
        var step = completedStep(e);
        Runnable close = () -> p.connection.accepting = false;
        // A third virtual position read would disconnect the player after the last session check.
        source.onLookup = () -> source.onLookup = () -> p.onPosition = () -> p.onPosition = close;
        e.players.tick();
        check(p.connection.accepting && now(step) == Outcome.COMMITTED && e.commits == 1,
                "delivered after an unchecked position callback");
        check(p.onPosition == close, "position hook missed");
        p.onPosition = null;
        e.players.clear();
    }

    private static void loginTail(Engine e) throws InterruptedException {
        var old = e.server.player;
        var level = e.server.level;
        level.registered = old;
        var step = completedStep(e, old, 11, 1);
        var next = new ServerPlayer(e.server, level);
        var source = level.getChunkSource();
        // Skip maintenance. Replace both registries on the delivery route's post-lookup position
        // read, leaving the old object, listener and loaded chunk otherwise unchanged.
        source.onLookup = () -> source.onLookup = () -> old.onPosition = () -> {
            e.server.player = next;
            level.registered = next;
        };
        e.players.tick();
        check(old != next && old.getUUID().equals(next.getUUID()) && old.connection != next.connection
                        && old.connection.player == old && old.connection.isAcceptingMessages()
                        && !old.hasDisconnected() && !old.isRemoved() && old.isAlive()
                        && e.server.getPlayerList().getPlayer(old.getUUID()) == next && level.registered == next,
                "late registry replacement missed");
        rebindState(e, 0, 0, 1, 0);
        check(now(step) == Outcome.STALE, "old result survived a same-UUID login");

        verifyReconnect(e, old, next);
    }

    private static void disconnectTail(Engine e, String name) throws InterruptedException {
        var old = e.server.player;
        var listener = old.connection;
        var level = e.server.level;
        level.registered = old;
        var step = completedStep(e, old, 11, 1);
        boolean death = name.equals("disconnect-dead");
        var next = death ? old : new ServerPlayer(e.server, level);
        Runnable change = switch (name) {
            case "disconnect-dead" -> () -> old.dead = true;
            case "disconnect-closed" -> () -> listener.accepting = false;
            case "disconnect-login" -> () -> {
                e.server.player = next;
                level.registered = next;
            };
            case "disconnect-listener" -> () -> old.connection = new ServerGamePacketListenerImpl(old);
            default -> throw new IllegalArgumentException(name);
        };
        // Skip maintenance and arm only the delivery route's hasDisconnected call.
        // The hook leaves hasDisconnected() false even if the player just died.
        var source = level.getChunkSource();
        source.onLookup = () -> source.onLookup = () -> old.onDisconnectCheck = change;
        e.players.tick();
        boolean login = name.equals("disconnect-login");
        var listed = login ? next : old;
        check(old.onDisconnectCheck == null && !old.hasDisconnected() && old.isAlive() == !death && !old.isRemoved()
                        && old.getUUID().equals(next.getUUID()) && listener.player == old && old.connection.player == old
                        && (old.connection != listener) == name.equals("disconnect-listener")
                        && listener.isAcceptingMessages() == !name.equals("disconnect-closed")
                        && e.server.getPlayerList().getPlayer(old.getUUID()) == listed && level.registered == listed,
                "wrong disconnect hook state " + name);
        check(now(step) == Outcome.STALE, "stale delivery after " + name + ": " + now(step));
        rebindState(e, 0, 0, 1, 0);
        if (death) {
            old.dead = false;
            check(e.players.describe(old).equals("playerClock=unbound"), "revival reused a retired clock");
        } else if (!login) {
            e.server.player = next;
            level.registered = next;
        }
        verifyReconnect(e, old, next);
    }

    private static void verifyReconnect(Engine e, ServerPlayer old, ServerPlayer next) throws InterruptedException {
        // A fresh poll must bind only the current session and deliver its own pair once.
        e.players.tick();
        rebindState(e, 1, 0, 1, 0);
        check((old == next || e.players.describe(old).equals("playerClock=unbound"))
                        && e.players.describe(next).startsWith("playerClock=active "),
                "current session did not own its clock");
        var timer = rebindTimer(e, next);
        var fresh = completedStep(e, next, 41, 1);
        rebindState(e, 1, 1, 1, 0);
        e.players.tick();
        check(now(timer) == Outcome.COMMITTED && now(fresh) == Outcome.COMMITTED, "fresh pair lost");
        rebindState(e, 1, 0, 1, 2);
        e.players.tick();
        rebindState(e, 1, 0, 1, 2);
        e.players.clear();
        rebindState(e, 0, 0, 1, 2);
    }

    private static void movedWhileChecking(Engine e, String name) throws InterruptedException {
        var p = e.server.player;
        var source = e.server.level.getChunkSource();
        Runnable change = () -> p.move(8, 0); // This destination is not loaded.
        Runnable move = switch (name) {
            case "moved-tail" -> () -> p.onAlive = () -> p.onUUID = change;
            case "position-tail" -> () -> p.onPosition = () -> p.onUUID = change;
            default -> () -> p.onAlive = change;
        };
        if (!name.equals("moved-admission")) {
            var task = completedStep(e);
            source.onLookup = () -> source.onLookup = move;
            e.players.tick();
            var status = e.players.status();
            check(p.chunkPosition().x == 8 && e.commits == 0 && now(task) == null
                            && metric(status, "playerTimers", 1) && metric(status, "playerSimulations", 1)
                            && metric(status, "playerSuspends", 1) && e.clocks.residents().attached() == 0,
                    "committed into an unloaded destination " + status);
            p.move(0, 0);
            e.players.tick();
            e.players.tick();
            check(now(task) == Outcome.COMMITTED && e.commits == 1
                            && metric(e.players.status(), "playerTimers", 0)
                            && metric(e.players.status(), "playerSimulations", 0),
                    "did not resume once at the loaded destination");
        } else {
            source.onLookup = move;
            var task = submit(e, p, true);
            check(p.chunkPosition().x == 8 && now(task) == Outcome.UNLOADED
                            && e.clocks.residents().attached() == 0 && metric(e.players.status(), "playerTimers", 0),
                    "admitted against the original chunk " + e.players.status());
        }
        e.players.clear();
    }

    private static void attachRefused(Engine e) throws ReflectiveOperationException, InterruptedException {
        var p = e.server.player;
        var field = IndependentRegions.class.getDeclaredField("executor");
        field.setAccessible(true);
        var pool = (ScheduledThreadPoolExecutor) field.get(e.clocks);
        var factory = pool.getThreadFactory();
        var refused = new CountDownLatch(1);
        pool.setThreadFactory(job -> { refused.countDown(); return null; });
        try {
            rebindTimer(e, p);
            throw new AssertionError("first player clock launch was not rejected");
        } catch (RejectedExecutionException expected) {
            check(refused.getCount() == 0, "failure did not reach the thread factory");
        } finally { pool.setThreadFactory(factory); }

        // The connection is still online, but a failed bind owns no clock or callback.
        String status = e.players.status();
        check(metric(status, "playerSessions", 1) && metric(status, "residentCount", 0)
                && metric(status, "playerTimers", 0) && metric(status, "playerSimulations", 0)
                && e.players.describe(p).equals("playerClock=unbound") && e.commits == 0, status);
        var timer = rebindTimer(e, p);
        var step = completedStep(e, p, 41, 1);
        rebindState(e, 1, 1, 0, 0);
        e.players.tick();
        check(now(timer) == Outcome.COMMITTED && now(step) == Outcome.COMMITTED, "retry did not deliver");
        rebindState(e, 1, 0, 0, 2);
        var pending = submit(e, p, false);
        e.players.clear();
        check(now(pending) == Outcome.STOPPED, "clear lost the pending timer");
        rebindState(e, 0, 0, 0, 2);
    }

    private static void run(String name) throws InterruptedException, ReflectiveOperationException {
        try (var e = new Engine()) {
            boolean disconnect = name.startsWith("disconnect-");
            boolean replacement = disconnect || name.equals("respawn-rebind") || name.equals("login-rebind") || name.equals("login-tail");
            if (name.equals("attach-refused")) attachRefused(e);
            else if (disconnect) disconnectTail(e, name);
            else if (name.equals("world-tail")) worldTail(e);
            else if (name.equals("route-end")) routeEnd(e);
            else if (name.equals("login-tail")) loginTail(e);
            else if (replacement) rebind(e, name.equals("respawn-rebind"));
            else if (name.equals("moved-admission") || name.equals("moved-delivery") || name.equals("moved-tail") || name.equals("position-tail"))
                movedWhileChecking(e, name);
            else if (name.equals("detached")) {
                e.players.tick();
                check(e.players.describe(e.server.player).startsWith("playerClock=active "), "missing live clock");
                e.clocks.setEnabled(false);
                check(e.players.describe(e.server.player).equals("playerClock=unbound"), "detached clock reported live");
                e.players.clear();
            } else if (name.equals("simulation-limit")) capacity(e, true, true);
            else if (name.equals("nested-alive") || name.equals("nested-lookup")) nested(e, name);
            else if (name.equals("reopen") || name.equals("delivery-stop") || name.startsWith("listener-"))
                duringDelivery(e, name);
            else if (name.startsWith("after-") || name.startsWith("simulate-")) {
                boolean simulation = name.startsWith("simulate-");
                String test = name.substring(name.indexOf('-') + 1);
                if (test.equals("capacity")) capacity(e, simulation, false);
                else admission(e, test, simulation);
            } else lifecycle(e, name);
            boolean once = name.equals("control") || name.equals("moved-delivery") || name.equals("moved-tail")
                    || name.equals("position-tail") || name.equals("route-end") || name.equals("world-tail");
            check(e.commits == (replacement || name.equals("attach-refused") ? 2 : once ? 1 : 0)
                    && e.clocks.residents().attached() == 0
                    && e.clocks.residents().rejected() == 0, "unexpected commit, orphan or core rejection");
        }
    }

    public static void main(String[] args) throws InterruptedException, ReflectiveOperationException {
        String[] cases = args.length == 0 ? CASES : args;
        int failed = 0;
        for (String name : cases) {
            try {
                run(name);
                System.out.println("PASS " + name);
            } catch (AssertionError | RuntimeException ex) {
                failed++;
                System.err.println("FAIL " + name);
                ex.printStackTrace(System.err);
            }
        }
        check(failed == 0, failed + " player admission case(s) failed");
    }
}

// Model the owner-side ordering in Engine.applyMode, outside a dimension batch.
final class Engine implements AutoCloseable {
    record Settings(boolean playerClocks) {}
    final Settings settings = new Settings(true);
    final MinecraftServer server = new MinecraftServer();
    // Allow a session plus 513 finite jobs. The core must not mask a player-limit bug.
    final IndependentRegions<ResourceKey<Level>> clocks =
            new IndependentRegions<>(2, 4, 514, 8, Thread.currentThread().getThreadGroup());
    final PlayerRegions players = new PlayerRegions(this, server);
    private boolean enabled = true;
    int cycles, commits;

    boolean belongsTo(MinecraftServer target) { return target == server; }
    boolean clockPolicy() { return enabled; }
    long healthMark() { return 1L; }

    void stop() {
        if (Thread.currentThread() != server.getRunningThread()) throw new AssertionError("off-owner getter");
        enabled = false;
        clocks.setEnabled(false);
        players.clear();
    }

    void cycle() {
        cycles++;
        stop();
        enabled = true;
        clocks.setEnabled(true);
    }

    @Override public void close() {
        clocks.close();
        if (!clocks.terminated()) throw new AssertionError("clock executor did not terminate");
    }
}

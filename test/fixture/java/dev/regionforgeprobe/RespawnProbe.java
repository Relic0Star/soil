package dev.regionforgeprobe;

import dev.regionforge.RegionForge;
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import dev.regionforge.mixin.EntityStateAccess;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;

/** A real death and client respawn share one listener across two player objects. */
final class RespawnProbe {
    private MinecraftServer server;
    private ServerPlayer old, next;
    private ServerGamePacketListenerImpl listener;
    private boolean pendingEnd, failed;
    private int finished;

    RespawnProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::register);
        MinecraftForge.EVENT_BUS.addListener(this::respawn);
        MinecraftForge.EVENT_BUS.addListener(this::frame);
    }

    private void register(RegisterCommandsEvent event) {
        // In 1.20.1 withSource returns this only when the source is already the server.
        event.getDispatcher().register(Commands.literal("rfrespawnprobe")
                .requires(s -> s.hasPermission(4) && s.getEntity() == null && s.withSource(s.getServer()) == s)
                .then(Commands.literal("arm").executes(c -> arm(c.getSource().getServer()))));
    }

    private int fail(String reason) {
        failed = true;
        System.out.println("RF_RESPAWN_FAIL reason=" + reason);
        return 0;
    }

    private int arm(MinecraftServer source) {
        var name = source.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        var engine = RegionForge.engine();
        if (server != null || failed || Thread.currentThread() != source.getRunningThread()
                || !source.isDedicatedServer() || !"127.0.0.1".equals(source.getLocalIp()) || name == null
                || !name.toString().matches("rf-residents-respawn-[a-z0-9-]{1,24}")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS)
                || engine == null || !engine.belongsTo(source) || !engine.players.enabled()
                || source.getPlayerList().getPlayers().size() != 1) return fail("fixture");
        var p = source.getPlayerList().getPlayers().get(0);
        if (p instanceof FakePlayer || !"RFRespawn".equals(p.getGameProfile().getName()) || p.connection == null
                || !(p.connection.connection.getRemoteAddress() instanceof InetSocketAddress remote)
                || remote.isUnresolved() || !remote.getAddress().isLoopbackAddress()) return fail("client");
        server = source;
        old = p;
        listener = p.connection;
        if (!live(p)) return fail("identity");
        players(p, "old", 1200);
        System.out.println("RF_RESPAWN_ARMED owner=" + owner());
        return 1;
    }

    private boolean owner() { return Thread.currentThread() == server.getRunningThread(); }

    private boolean listed(ServerPlayer p) {
        var list = server.getPlayerList();
        return list.getPlayers().size() == 1 && list.getPlayers().get(0) == p && list.getPlayer(p.getUUID()) == p;
    }

    private boolean registered(ServerPlayer p) {
        var level = p.serverLevel();
        var callback = ((EntityStateAccess)p).regionforge$levelCallback();
        return server.getLevel(level.dimension()) == level && level.getEntity(p.getUUID()) == p
                && callback != null && callback != EntityInLevelCallback.NULL;
    }

    private boolean loaded(ServerPlayer p) {
        var pos = p.chunkPosition();
        return p.serverLevel().getChunkSource().getChunkNow(pos.x, pos.z) != null;
    }

    private boolean shared(ServerPlayer p) {
        return old.connection == listener && p.connection == listener && listener.connection.getPacketListener() == listener;
    }

    private boolean live(ServerPlayer p) {
        return listed(p) && registered(p) && loaded(p) && p.isAlive() && !p.isRemoved() && shared(p)
                && listener.isAcceptingMessages() && !p.hasDisconnected() && listener.player == p;
    }

    private void respawn(PlayerEvent.PlayerRespawnEvent event) {
        if (old == null || failed) return;
        if (!owner() || next != null || !(event.getEntity() instanceof ServerPlayer p)) { fail("event"); return; }
        boolean replaced = old != p && old.getUUID().equals(p.getUUID()) && !(p instanceof FakePlayer);
        boolean listed = listed(p), registered = registered(p), loaded = loaded(p), shared = shared(p);
        boolean alive = p.isAlive() && !p.isRemoved(), accepting = listener.isAcceptingMessages() && !p.hasDisconnected();
        boolean listenerOld = listener.player == old;
        System.out.println("RF_RESPAWN_EVENT owner=" + owner() + " replaced=" + replaced + " listed=" + listed
                + " registered=" + registered + " alive=" + alive + " loaded=" + loaded + " shared=" + shared
                + " accepting=" + accepting + " listenerOld=" + listenerOld + " oldRemoved=" + old.isRemoved());
        if (!replaced || !old.isRemoved() || !listed || !registered || !alive || !loaded || !shared || !accepting || !listenerOld) {
            fail("window");
            return;
        }
        next = p;
        players(p, "event", 1);
        observe("event", "afterEntity", RegionScheduler.afterEntity(p, 1, e -> write(e, "event", "afterEntity", 1)));
        observe("event", "simulateEntity", RegionScheduler.simulateEntity(p, 1, 0, n -> n + 1,
                (e, n) -> write(e, "event", "simulateEntity", n)));
        // Exercise a synchronous owner drain before vanilla transfers listener.player.
        RegionForge.engine().players.tick();
        System.out.println("RF_RESPAWN_DURING owner=" + owner() + " listenerOld=" + (listener.player == old));
        if (listener.player != old || !shared(p)) { fail("handoff"); return; }
        pendingEnd = true;
    }

    private void frame(TickEvent.ServerTickEvent event) {
        if (!pendingEnd || failed || event.phase != TickEvent.Phase.END) return;
        pendingEnd = false;
        System.out.println("RF_RESPAWN_END owner=" + owner() + " listenerNew=" + (listener.player == next));
        if (!owner() || event.getServer() != server || !live(next)) { fail("end"); return; }
        players(next, "end", 1);
    }

    private void players(ServerPlayer p, String role, int ticks) {
        observe(role, "afterPlayer", RegionScheduler.afterPlayer(p, ticks, e -> write(e, role, "afterPlayer", 1)));
        observe(role, "simulatePlayer", RegionScheduler.simulatePlayer(p, ticks, 0, n -> n + 1,
                (e, n) -> write(e, role, "simulatePlayer", n)));
    }

    private void write(Entity actual, String role, String api, int steps) {
        if (failed || !owner() || role.equals("old") || actual != next || steps != 1 || !live(next)
                || !actual.addTag("ok_" + role + "_" + api)) {
            fail("write_" + role + "_" + api);
            throw new AssertionError("invalid respawn delivery");
        }
        System.out.println("RF_RESPAWN_WRITE role=" + role + " api=" + api + " owner=" + owner() + " target=" + (actual == next));
    }

    private void observe(String role, String api, RegionTask task) {
        task.result().whenComplete((outcome, error) -> {
            System.out.println("RF_RESPAWN_RESULT role=" + role + " api=" + api + " outcome="
                    + (error == null ? outcome : "THREW") + " owner=" + owner());
            if (!owner() || error != null) { fail("result_" + role + "_" + api); return; }
            if (++finished == 8 && !failed) {
                System.out.println("RF_RESPAWN_DONE");
                old = next = null;
                listener = null;
            }
        });
    }
}

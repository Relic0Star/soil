package dev.regionforgeprobe;

import dev.regionforge.RegionForge;
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import dev.regionforge.mixin.EntityStateAccess;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;

/** One real loopback connection, then a new login under the same UUID. */
final class SessionProbe {
    private record Session(ServerPlayer player, ServerGamePacketListenerImpl listener, ServerLevel level,
                           UUID id, LevelChunk chunk, EntityInLevelCallback registration) {
        boolean valid(boolean connected) {
            var server = level.getServer();
            if (Thread.currentThread() != server.getRunningThread()) return false;
            var list = server.getPlayerList();
            var pos = player.chunkPosition();
            return player.connection == listener && listener.player == player
                    && listener.connection.getPacketListener() == listener
                    && listener.isAcceptingMessages() == connected && !player.hasDisconnected()
                    && player.isAlive() && !player.isRemoved() && player.getUUID().equals(id)
                    && list.getPlayers().size() == 1 && list.getPlayers().get(0) == player && list.getPlayer(id) == player
                    && player.level() == level && server.getLevel(level.dimension()) == level && level.getEntity(id) == player
                    && chunk != null && level.getChunkSource().getChunkNow(pos.x,pos.z) == chunk
                    && registration != null && registration != EntityInLevelCallback.NULL
                    && ((EntityStateAccess)player).regionforge$levelCallback() == registration;
        }
    }

    private Session old;
    private int remaining;
    private boolean closed, failed, fresh;
    private final Set<String> captured = new HashSet<>(), finished = new HashSet<>();

    SessionProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::register);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST,this::frame);
    }

    private void register(RegisterCommandsEvent event) {
        var command = Commands.literal("rfsnapshot").requires(s -> s.hasPermission(4));
        for (String action : List.of("close","fresh"))
            command.then(Commands.literal(action).then(Commands.literal("RFSlow")
                    .executes(c -> arm(c.getSource().getServer(),action.equals("fresh")))));
        event.getDispatcher().register(command);
    }

    private int fail(String reason) {
        failed = true;
        remaining = 0;
        System.out.println("RF_SNAPSHOT_FAIL_"+reason);
        return 0;
    }

    static boolean fixture(MinecraftServer server) {
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return server.isDedicatedServer() && Thread.currentThread() == server.getRunningThread()
                && "127.0.0.1".equals(server.getLocalIp()) && name != null
                && name.toString().matches("rf-residents-snap-[a-z0-9-]{1,24}")
                && Files.isRegularFile(Path.of(".regionforge-test-only"),LinkOption.NOFOLLOW_LINKS);
    }

    static boolean fixtureClient(ServerPlayer p) {
        return !(p instanceof FakePlayer) && p.getGameProfile().getName().equals("RFSlow") && p.connection != null
                && p.connection.connection.getRemoteAddress() instanceof InetSocketAddress remote
                && !remote.isUnresolved() && remote.getAddress().isLoopbackAddress();
    }

    private int arm(MinecraftServer server, boolean next) {
        var engine = RegionForge.engine();
        if (failed || fresh || !fixture(server) || engine == null || !engine.belongsTo(server)
                || engine.tasks.pending() != 0 || engine.clocks.stats().pending() != 0
                || server.getPlayerList().getPlayers().size() != 1) return fail("fixture");
        var p = server.getPlayerList().getPlayers().get(0);
        if (!fixtureClient(p)) return fail("client");
        var pos = p.chunkPosition();
        var s = new Session(p,p.connection,p.serverLevel(),p.getUUID(),
                p.serverLevel().getChunkSource().getChunkNow(pos.x,pos.z),((EntityStateAccess)p).regionforge$levelCallback());
        if (!s.valid(true) || s.level.getServer() != server) return fail("identity");
        if (next) {
            if (!closed || finished.size() != 5 || old.player == p || old.listener == p.connection
                    || !old.id.equals(s.id)) return fail("login");
            fresh = true;
            submit(s,"mailfresh");
            submit(s,"clockfresh");
        } else {
            if (old != null) return fail("duplicate");
            old = s;
            remaining = 40;
            submit(s,"clockold");
        }
        return 1;
    }

    private void submit(Session s, String id) {
        boolean gap = id.endsWith("gap"), live = id.endsWith("fresh");
        Function<Entity,Integer> capture = e -> {
            if (e != s.player || !s.valid(!gap) || !captured.add(id)) throw new AssertionError("capture "+id);
            System.out.println("RF_SNAPSHOT_CAPTURE_"+id);
            return 1;
        };
        BiConsumer<Entity,Integer> commit = (e,n) -> {
            // A result published between HIGHEST and NORMAL is still an online preflight.
            if (id.equals("clockold") && remaining > 0 && !closed && e == s.player && n == 1 && s.valid(true)) return;
            if (e != s.player || !s.valid(live) || n != 1 || !e.addTag("ok_"+id))
                throw new AssertionError("write "+id);
            System.out.println("RF_SNAPSHOT_WRITE_"+id);
        };
        var server = s.level.getServer();
        observe(s,id,id.startsWith("clock")
                ? RegionScheduler.submitIndependentEntity(server,s.level.dimension(),s.id,capture,n->n,commit)
                : RegionScheduler.submitEntity(server,s.level.dimension(),s.id,capture,n->n,commit));
    }

    private void observe(Session s, String id, RegionTask task) {
        task.result().whenComplete((result,error) -> {
            if (id.equals("clockold") && remaining > 0 && !closed && error == null
                    && result == Outcome.COMMITTED && s.valid(true) && captured.remove(id)) {
                System.out.println("RF_SNAPSHOT_RETRY");
                submit(s,id);
                return;
            }
            boolean live = id.endsWith("fresh");
            if (!s.valid(live) || !finished.add(id) || error != null) { fail("delivery_"+id); return; }
            System.out.println("RF_SNAPSHOT_RESULT_"+id+"_"+result);
            Outcome expected = id.endsWith("old") ? Outcome.STALE : id.endsWith("gap") ? Outcome.UNLOADED : Outcome.COMMITTED;
            if (result != expected || (id.endsWith("gap") && captured.contains(id))) fail("outcome_"+id);
            if (!failed && live && finished.size() == 7) System.out.println("RF_SNAPSHOT_DONE_fresh");
        });
    }

    private void frame(TickEvent.ServerTickEvent event) {
        if (remaining == 0 || event.phase != TickEvent.Phase.START) return;
        var server = event.getServer();
        var engine = RegionForge.engine();
        if (!fixture(server) || old.level.getServer() != server || !old.valid(true) || engine == null
                || !engine.belongsTo(server) || engine.tasks.pending() != 0) { fail("window"); return; }
        var stats = engine.clocks.stats();
        if (stats.pending() != 1 || --remaining == 0) { fail("ready"); return; }
        if (stats.ready() != 1 || !captured.contains("clockold")) return;
        remaining = 0;
        var pos = old.player.chunkPosition();
        // Capture both ordinary jobs before the first commit closes the socket.
        observe(old,"close",RegionScheduler.submit(server,old.level.dimension(),pos.x,pos.z,l->1,n->n,(level,n)->{
            if (failed || !captured.contains("mailold") || level != old.level || !old.valid(true) || !fixture(server))
                throw new AssertionError("close precondition");
            old.listener.connection.disconnect(Component.literal("fixture complete"));
            closed = true;
            System.out.println("RF_SNAPSHOT_CLOSED");
        }));
        submit(old,"mailold");
        engine.tasks.drain(false);
        if (!closed || !old.valid(false)) { fail("cleanup"); return; }
        submit(old,"mailgap");
        submit(old,"clockgap");
        engine.clocks.drain();
        engine.tasks.drain(false);
        if (finished.size() != 5 || !old.valid(false)) fail("incomplete");
        else if (!failed) System.out.println("RF_SNAPSHOT_DONE_close");
    }
}

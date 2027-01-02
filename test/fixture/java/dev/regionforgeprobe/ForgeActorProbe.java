package dev.regionforgeprobe;

import com.mojang.authlib.GameProfile;
import dev.regionforge.RegionForge;
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import dev.regionforge.mixin.EntityStateAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;

/** One synthetic Forge actor in a fresh world, never logged in through PlayerList. */
final class ForgeActorProbe {
    private MinecraftServer server;
    private ServerLevel level;
    private FakePlayer actor;
    private UUID id;
    private LevelChunk chunk;
    private boolean indexed;
    private volatile boolean failed;
    private int ticks;
    private final Set<String> captured = new HashSet<>(), committed = new HashSet<>(), finished = new HashSet<>();

    ForgeActorProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::register);
        MinecraftForge.EVENT_BUS.addListener(this::frame);
        MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> {
            if (actor != null && e.getServer() == server) { fail("stopping"); remove(); }
        });
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfactorprobe")
                .requires(s -> s.hasPermission(4) && s.getEntity() == null && s.withSource(s.getServer()) == s)
                .then(Commands.literal("arm").executes(c -> arm(c.getSource().getServer()))));
    }

    private int fail(String reason) {
        failed = true;
        System.out.println("RF_ACTOR_FAIL reason=" + reason);
        return 0;
    }

    private boolean owner() { return Thread.currentThread() == server.getRunningThread(); }

    private boolean emptyAccounts() {
        for (var resource : new LevelResource[]{LevelResource.PLAYER_DATA_DIR, LevelResource.PLAYER_OLD_DATA_DIR,
                LevelResource.PLAYER_STATS_DIR, LevelResource.PLAYER_ADVANCEMENTS_DIR}) {
            var dir = server.getWorldPath(resource);
            if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) continue;
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return false;
            try (var files = Files.newDirectoryStream(dir)) {
                if (files.iterator().hasNext()) return false;
            } catch (IOException ex) { return false; }
        }
        return true;
    }

    private boolean isolated(boolean present) {
        if (server.getConnection() == null || !server.getConnection().getConnections().isEmpty()
                || !server.getPlayerList().getPlayers().isEmpty() || server.getPlayerList().getPlayer(id) != null) return false;
        for (var world : server.getAllLevels()) {
            if (present && world == level) {
                if (world.players().size() != 1 || world.players().get(0) != actor || world.getEntity(id) != actor) return false;
            } else if (!world.players().isEmpty() || world.getEntity(id) != null) return false;
        }
        return server.overworld() == level;
    }

    // ServerPlayer construction searches around shared spawn. Do not generate that terrain for the probe.
    private boolean spawnLoaded() {
        int radius = server.getSpawnRadius(level);
        if (radius < 0 || radius > 32) return false;
        var pos = level.getSharedSpawnPos();
        int r = radius + 2;
        for (int x = (pos.getX() - r) >> 4; x <= (pos.getX() + r) >> 4; x++)
            for (int z = (pos.getZ() - r) >> 4; z <= (pos.getZ() + r) >> 4; z++)
                if (level.getChunkSource().getChunkNow(x, z) == null) return false;
        return true;
    }

    private int arm(MinecraftServer source) {
        if (server != null || failed || Thread.currentThread() != source.getRunningThread()) return fail("arm");
        server = source;
        level = server.overworld();
        id = UUID.randomUUID();
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        var engine = RegionForge.engine();
        if (!server.isDedicatedServer() || !"127.0.0.1".equals(server.getLocalIp()) || name == null
                || !name.toString().matches("rf-actor-check-[a-z0-9-]{1,24}")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS)
                || engine == null || !engine.belongsTo(server) || !engine.players.enabled()
                || !isolated(false) || !emptyAccounts() || !spawnLoaded()) return fail("fixture");
        var profile = new GameProfile(id, "[RF" + id.toString().substring(0, 10) + "]");
        var fake = FakePlayerFactory.get(level, profile);
        if (fake.getGameProfile() != profile || !fake.getUUID().equals(id)) return fail("profile");
        actor = fake;
        var pos = actor.chunkPosition();
        chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
        if (!valid(false)) return fail("absent");
        System.out.println("RF_ACTOR_ARMED owner=true indexed=false listed=false connected=false");
        snapshots(false);
        return 1;
    }

    private boolean valid(boolean present) {
        if (!owner() || actor == null || actor.level() != level || actor.isRemoved() || !actor.isAlive()
                || !actor.getUUID().equals(id) || actor.connection == null || actor.connection.isAcceptingMessages()
                || actor.connection.player != actor || actor.isAddedToWorld() != present || !isolated(present)) return false;
        var pos = actor.chunkPosition();
        var callback = ((EntityStateAccess)actor).regionforge$levelCallback();
        return chunk != null && level.getChunkSource().getChunkNow(pos.x, pos.z) == chunk
                && callback != null && (callback != EntityInLevelCallback.NULL) == present;
    }

    private void snapshots(boolean present) {
        for (String api : new String[]{"submitEntity", "submitIndependentEntity"}) {
            Function<Entity,Integer> capture = e -> {
                if (!present || !valid(true) || e != actor || !captured.add(api)) throw new AssertionError("capture");
                System.out.println("RF_ACTOR_CAPTURE api=" + api + " owner=true target=true");
                return 41;
            };
            BiConsumer<Entity,Integer> commit = (e, n) -> {
                if (!present || !valid(true) || e != actor || n != 42 || !captured.contains(api) || !committed.add(api))
                    throw new AssertionError("commit");
                System.out.println("RF_ACTOR_COMMIT api=" + api + " owner=true target=true value=" + n);
            };
            observe(api, present ? Outcome.COMMITTED : Outcome.UNLOADED, api.equals("submitEntity")
                    ? RegionScheduler.submitEntity(server, level.dimension(), id, capture, n -> n + 1, commit)
                    : RegionScheduler.submitIndependentEntity(server, level.dimension(), id, capture, n -> n + 1, commit));
        }
    }

    private static void forbidden(Entity e) { throw new AssertionError("unexpected player callback"); }

    private void observe(String api, Outcome expected, RegionTask job) {
        String phase = indexed ? "indexed" : "absent";
        job.result().whenComplete((outcome, error) -> {
            System.out.println("RF_ACTOR_RESULT phase=" + phase + " api=" + api + " outcome="
                    + (error == null ? outcome : "THREW") + " owner=" + owner());
            if (!owner() || error != null || outcome != expected || !finished.add(phase + "_" + api)
                    || !valid(indexed) || (expected == Outcome.COMMITTED && !committed.contains(api))) fail("result_" + api);
        });
    }

    private void frame(TickEvent.ServerTickEvent event) {
        if (actor == null || event.phase != TickEvent.Phase.END || event.getServer() != server) return;
        try {
            if (failed) return;
            if (++ticks > 200 || !valid(indexed)) { fail("lifetime"); return; }
            if (!indexed && finished.size() == 2) {
                // addNewPlayer may evict a duplicate UUID. The preceding owner check requires an empty slot.
                level.addNewPlayer(actor);
                indexed = true;
                if (!valid(true)) { fail("registration"); return; }
                System.out.println("RF_ACTOR_REGISTERED owner=true indexed=true listed=false connected=false");
                snapshots(true);
                observe("afterPlayer", Outcome.UNLOADED, RegionScheduler.afterPlayer(actor, 1, ForgeActorProbe::forbidden));
                observe("simulatePlayer", Outcome.UNLOADED, RegionScheduler.simulatePlayer(actor, 1, 0,
                        n -> n + 1, (e, n) -> forbidden(e)));
                observe("afterEntity", Outcome.UNLOADED, RegionScheduler.afterEntity(actor, 1, ForgeActorProbe::forbidden));
                observe("simulateEntity", Outcome.UNLOADED, RegionScheduler.simulateEntity(actor, 1, 0,
                        n -> n + 1, (e, n) -> forbidden(e)));
            }
        } catch (RuntimeException | AssertionError | LinkageError ex) {
            fail("phase");
        } finally {
            if (failed || finished.size() == 8) remove();
        }
    }

    private void remove() {
        if (!actor.isRemoved()) level.removePlayerImmediately(actor, Entity.RemovalReason.DISCARDED);
        boolean removed = actor.isRemoved() && !actor.isAddedToWorld() && isolated(false)
                && ((EntityStateAccess)actor).regionforge$levelCallback() == EntityInLevelCallback.NULL;
        actor = null;
        if (!owner() || !removed || !emptyAccounts()) { fail("cleanup"); return; }
        System.out.println("RF_ACTOR_REMOVED owner=true indexed=false listed=false removed=true");
        if (!failed && finished.size() == 8 && captured.size() == 2 && committed.equals(captured))
            System.out.println("RF_ACTOR_DONE");
    }
}

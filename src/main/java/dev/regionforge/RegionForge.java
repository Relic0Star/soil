package dev.regionforge;

import com.mojang.logging.LogUtils;
import com.mojang.brigadier.arguments.LongArgumentType;
import dev.regionforge.core.Settings;
import dev.regionforge.core.LoginPacer;
import dev.regionforge.runtime.Engine;
import dev.regionforge.runtime.DestinationPrep;
import dev.regionforge.runtime.HandoffCommand;
import dev.regionforge.runtime.CompatibilityCommand;
import net.minecraft.commands.*;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerNegotiationEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.*;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

@Mod("regionforge")
public final class RegionForge {
    public static final Logger LOG = LogUtils.getLogger();
    private static volatile Engine current;
    private static volatile Engine.FinalWrites finalWrites;
    private volatile LoginPacer logins;

    public RegionForge() {
        if (FMLEnvironment.dist != Dist.DEDICATED_SERVER) return;
        if (Boolean.getBoolean("regionforge.bypass")) {
            LOG.warn("[RegionForge] Forge-only boot: RegionForge mixins and worker pools disabled");
            return;
        }
        MinecraftForge.EVENT_BUS.addListener(this::start);
        MinecraftForge.EVENT_BUS.addListener(this::stop);
        MinecraftForge.EVENT_BUS.addListener(this::stopped);
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::beforeTick);
        MinecraftForge.EVENT_BUS.addListener(this::negotiate);
    }
    public static Engine engine() { return current; }
    public static Engine.FinalWrites finalWrites() { return finalWrites; }

    private void start(ServerStartedEvent event) {
        if (!event.getServer().isDedicatedServer()) return;
        Settings settings;
        try { settings = Settings.load(FMLPaths.CONFIGDIR.get().resolve("regionforge.properties")); }
        catch (Exception e) {
            LOG.error("Invalid regionforge.properties. All parallel features disabled.", e);
            settings = Settings.disabled();
        }
        releaseLogins();
        finishWrites();
        if (current != null) current.close();
        current = new Engine(event.getServer(), settings);
        logins = new LoginPacer(settings.enabled() ? settings.loginBudget() : 0);
        LOG.info("[RegionForge] {}", logins.snapshot());
        current.status().forEach(line -> LOG.info("[RegionForge] {}", line));
    }

    private void negotiate(PlayerNegotiationEvent event) {
        var queue = logins;
        if (queue == null || !queue.enabled()) return;
        var next = queue.defer(event.getConnection()::isConnected);
        if (next != null) event.enqueueWork(next);
    }

    private void releaseLogins() {
        var queue = logins;
        logins = null;
        if (queue != null) {
            queue.close();
            LOG.info("[RegionForge] Closed {}", queue.snapshot());
        }
    }

    private void beforeTick(TickEvent.ServerTickEvent event) {
        Engine e = current;
        if (e == null) return;
        if (event.phase == TickEvent.Phase.START) {
            e.beforeTick(event.getServer(), logins);
        } else if (event.phase == TickEvent.Phase.END) e.afterTick(event.getServer());
    }

    private void stop(ServerStoppingEvent event) {
        Engine e = current;
        if (e == null || !e.belongsTo(event.getServer())) return;
        current = null;
        releaseLogins();
        finalWrites = e.stopForSave();
        if (finalWrites != null) LOG.info("[RegionForge] Final save begin {}", e.writers.status());
        else reportStopped(e);
    }
    private void stopped(ServerStoppedEvent event) {
        var writes = finalWrites;
        if (writes != null && writes.server() == event.getServer()) finishWrites();
        // The exceptional Forge shutdown path can skip ServerStoppingEvent.
        Engine e = current;
        if (e != null && e.belongsTo(event.getServer())) {
            current = null;
            releaseLogins();
            e.close();
            reportStopped(e);
        }
    }
    private static void finishWrites() {
        var writes = finalWrites;
        if (writes == null) return;
        finalWrites = null;
        writes.pool().close();
        LOG.info("[RegionForge] Final save end {}", writes.pool().status());
        LOG.info("[RegionForge] All worker threads stopped");
    }
    private static void reportStopped(Engine e) {
        if (e.clocks.terminated()) LOG.info("[RegionForge] All worker threads stopped");
        else LOG.warn("[RegionForge] Detached clock worker still running, world access disabled");
    }
    private void commands(RegisterCommandsEvent event) {
        var root = Commands.literal("regionforge").requires(source -> source.hasPermission(2))
                .executes(ctx -> show(ctx.getSource()))
                .then(Commands.literal("status").executes(ctx -> show(ctx.getSource())))
                .then(DestinationPrep.command())
                .then(HandoffCommand.command())
                .then(Commands.literal("nearby").executes(ctx -> {
                    var source = ctx.getSource();
                    var position = net.minecraft.core.BlockPos.containing(source.getPosition());
                    var pos = new net.minecraft.world.level.ChunkPos(position);
                    int count = source.getLevel().getChunkSource().chunkMap.getPlayersCloseForSpawning(pos).size();
                    source.sendSuccess(() -> Component.literal("spawnChunk=" + pos.x + "," + pos.z
                            + " spawnNearby=" + count), false);
                    return count;
                }))
                .then(Commands.literal("logins").executes(ctx -> {
                    var queue = logins;
                    if (queue == null) return 0;
                    var stats = queue.snapshot();
                    ctx.getSource().sendSuccess(() -> Component.literal(stats.toString()), false);
                    return 1;
                }))
                .then(Commands.literal("arrivals").executes(ctx -> {
                    var e = current;
                    if (e == null) return 0;
                    ctx.getSource().sendSuccess(() -> Component.literal(e.arrivalsStatus()),false);
                    return 1;
                }))
                .then(Commands.literal("randomindex").executes(ctx -> {
                    var e = current;
                    if (e == null) return 0;
                    ctx.getSource().sendSuccess(() -> Component.literal(e.tickIndex.status()),false);
                    return 1;
                }))
                .then(Commands.literal("autosave").executes(ctx -> {
                    var e = current;
                    if (e == null) return 0;
                    ctx.getSource().sendSuccess(() -> Component.literal(e.autosaveStatus()),false);
                    return 1;
                }))
                .then(Commands.literal("writes").executes(ctx -> {
                    var e = current;
                    if (e == null) return 0;
                    ctx.getSource().sendSuccess(() -> Component.literal(e.writerStatus()),false);
                    return 1;
                }))
                .then(Commands.literal("packing").executes(ctx -> {
                    var e = current;
                    if (e == null) return 0;
                    ctx.getSource().sendSuccess(() -> Component.literal(e.packingStatus()),false);
                    return 1;
                }))
                .then(Commands.literal("cpu").executes(ctx -> {
                    var e = current;
                    if (e == null) return 0;
                    for (String line : e.cpu()) ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                    return 1;
                }))
                .then(Commands.literal("health")
                    .then(Commands.literal("mark").executes(ctx -> {
                        var e = current;
                        if (e == null) return 0;
                        long cursor = e.healthMark();
                        ctx.getSource().sendSuccess(() -> Component.literal("health cursor=" + cursor),false);
                        return 1;
                    }))
                    .then(Commands.literal("since").then(Commands.argument("cursor",LongArgumentType.longArg(0))
                        .executes(ctx -> {
                            var e = current;
                            if (e == null) return 0;
                            var measured = e.healthSince(LongArgumentType.getLong(ctx,"cursor"));
                            if (measured.isEmpty()) {
                                ctx.getSource().sendFailure(Component.literal("No complete continuous tick history for this cursor."));
                                return 0;
                            }
                            String report = measured.get().describe() + " cursor=" + e.healthMark();
                            ctx.getSource().sendSuccess(() -> Component.literal(report),false);
                            return measured.get().samples();
                        })))
                    .executes(ctx -> {
                    var e = current;
                    if (e == null) return 0;
                    for (String line : e.health()) ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                    return 1;
                }))
                .then(CompatibilityCommand.command())
                .then(Commands.literal("player").then(Commands.argument("target", EntityArgument.player()).executes(ctx -> {
                    var e = current;
                    if (e == null) return 0;
                    String status = e.players.describe(EntityArgument.getPlayer(ctx, "target"));
                    ctx.getSource().sendSuccess(() -> Component.literal(status), false);
                    return 1;
                })))
                .then(Commands.literal("regions").executes(ctx -> {
                    Engine e = current;
                    if (e == null) return 0;
                    for (String line : e.clockStatus()) ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                    return 1;
                }));
        for (String mode : new String[]{"off", "safe", "auto"}) {
            root.then(Commands.literal(mode).requires(source -> source.hasPermission(4)).executes(ctx -> {
                Engine e = current;
                if (e == null) return 0;
                if (!e.trySwitchMode(mode)) {
                    ctx.getSource().sendFailure(Component.literal("RegionForge is ticking dimensions, changing mode or shutting down. No change applied."));
                    return 0;
                }
                return show(ctx.getSource());
            }));
        }
        event.getDispatcher().register(root);
    }
    private static int show(CommandSourceStack source) {
        Engine e = current;
        if (e == null) {
            source.sendFailure(Component.literal("RegionForge is not active."));
            return 0;
        }
        for (String line : e.status()) source.sendSuccess(() -> Component.literal(line), false);
        return 1;
    }
}

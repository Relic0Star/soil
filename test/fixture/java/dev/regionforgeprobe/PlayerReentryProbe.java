package dev.regionforgeprobe;

import dev.regionforge.RegionForge;
import dev.regionforge.api.RegionScheduler;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;

/** Two alarms share a paused player clock. Only the first action attempts a nested drain. */
final class PlayerReentryProbe {
    PlayerReentryProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfplayerreentry").requires(s -> s.hasPermission(4))
                .executes(c -> arm(c.getSource().getServer())));
    }

    private int arm(MinecraftServer server) {
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        var owner = server.getRunningThread();
        if (!server.isDedicatedServer() || Thread.currentThread() != owner || name == null
                || !name.toString().matches("rf-player-reentry-[a-z0-9-]{1,30}")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS)
                || server.getPlayerList().getPlayers().size() != 1) return 0;
        var player = server.getPlayerList().getPlayers().get(0);
        var trace = new ArrayList<String>();
        var first = RegionScheduler.afterPlayer(player, 1, current -> {
            if (current != player || Thread.currentThread() != owner) throw new AssertionError("wrong first recipient or owner");
            trace.add("enter");
            RegionForge.engine().players.tick();
            trace.add("return");
        });
        var second = RegionScheduler.afterPlayer(player, 1, current -> {
            if (current != player || Thread.currentThread() != owner) throw new AssertionError("wrong second recipient or owner");
            trace.add("second");
        });
        first.result().thenCombine(second.result(), (a, b) -> a + "," + b).whenComplete((outcomes, error) ->
                System.out.println("RF_PLAYER_REENTRY_DONE trace=" + String.join(",", trace)
                        + " outcomes=" + (error == null ? outcomes : error)));
        System.out.println("RF_PLAYER_REENTRY_ARMED");
        return 1;
    }
}

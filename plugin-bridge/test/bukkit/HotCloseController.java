package check.welcome;

import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

/** Keep the synchronous Forge route alive while the distinct menu owner stops. */
final class HotCloseController {
    private final Welcome plugin;
    private final Player player;
    private final Soil.Subscription route;
    private boolean called;

    HotCloseController(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
        route=Soil.plugin(plugin).listen("hotclose",this::stop);
    }
    private byte[] stop(String sender,byte[] data) {
        if (called || !sender.equals("mod:soilcheck") || !Bukkit.isPrimaryThread() ||
                !new String(data,StandardCharsets.UTF_8).equals(player.getUniqueId().toString()) ||
                Bukkit.getPlayer(player.getUniqueId())!=player || player.getGameMode()!=GameMode.SURVIVAL)
            throw new AssertionError("Unexpected hot close callback");
        called=true;
        var manager=Bukkit.getPluginManager();
        var owner=manager.getPlugin("SoilPaper");
        if (owner==null || !owner.isEnabled()) throw new AssertionError("Missing menu owner");
        manager.disablePlugin(owner);
        if (owner.isEnabled()) throw new AssertionError("Menu owner still enabled");
        plugin.getLogger().info("WITNESS hotclose disabled");
        // Let Forge finish the old Close and the synchronous route return
        // before registering any listeners for the new enable cycle.
        Bukkit.getScheduler().runTask(plugin,()->{
            route.close();
            manager.enablePlugin(owner);
            if (!owner.isEnabled()) throw new AssertionError("Menu owner failed to restart");
        });
        return data;
    }
}

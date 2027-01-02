package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Armed after WorldEdit selects the two cells, detached before its real edit. */
final class SlashCommandProbe implements Listener {
    private final Welcome plugin;
    private final Player player;
    private int step;

    private SlashCommandProbe(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
    }

    static void start(Welcome plugin,Player player) {
        if (!Boolean.getBoolean("soilcheck.registry") || !Bukkit.isPrimaryThread() ||
                !Bukkit.getPluginManager().isPluginEnabled("WorldEdit") ||
                !"SoilTester".equals(player.getName()) || Bukkit.getPlayer(player.getUniqueId())!=player)
            throw new AssertionError("Expected the WorldEdit test session");
        var probe=new SlashCommandProbe(plugin,player);
        Bukkit.getPluginManager().registerEvents(probe,plugin);
        probe.witness("armed");
    }

    private void witness(String stage) { plugin.getLogger().info("WITNESS slash command "+stage); }

    @EventHandler public void quit(PlayerQuitEvent event) {
        if (event.getPlayer()==player) HandlerList.unregisterAll(this);
    }

    @EventHandler public void command(PlayerCommandPreprocessEvent event) {
        if (event.getPlayer()!=player) return;
        String input=event.getMessage();
        if (!Bukkit.isPrimaryThread() || event.isAsynchronous() || event.isCancelled() ||
                Bukkit.getPlayer(player.getUniqueId())!=player) {
            HandlerList.unregisterAll(this);
            throw new AssertionError("Unexpected slash command session");
        }
        if (step==0 && input.equals("//set glass")) {
            step++;
            event.setCancelled(true);
            witness("cancel "+input);
        } else if (step==1 && input.equals("//set stone")) {
            step++;
            event.setMessage("/list");
            witness("rewrite "+input+" -> "+event.getMessage());
        } else {
            HandlerList.unregisterAll(this);
            if (step!=2 || !input.equals("/list"))
                throw new AssertionError("Unexpected slash command at step "+step);
            witness("pass "+input);
        }
    }
}

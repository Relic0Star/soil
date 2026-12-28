package check.paper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

public final class PaperCheck extends JavaPlugin implements Listener {
    @Override public void onEnable() {
        if (!Bukkit.getPluginManager().isPluginEnabled("SoilWelcome")) throw new AssertionError("dependency");
        Bukkit.getPluginManager().registerEvents(this,this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            if (!Bukkit.isPrimaryThread() || !"SoilPaper".equals(getPluginMeta().getName()))
                throw new AssertionError("region scheduler");
            getLogger().info("WITNESS paper global");
        }, 3);
    }
    @EventHandler public void chat(io.papermc.paper.event.player.AsyncChatEvent e) {
        if (!e.isAsynchronous() || Bukkit.isPrimaryThread() || !e.viewers().contains(e.getPlayer()))
            throw new AssertionError("Paper chat thread/viewers");
        switch (e.signedMessage().message()) {
            case "soil-chat-muted" -> {
                if (!e.isCancelled()) throw new AssertionError("Lost legacy cancellation");
                getLogger().info("WITNESS paper saw muted");
            }
            case "soil-chat-paper" -> e.message(Component.text("Paper edited",NamedTextColor.GREEN));
            case "soil-chat-no-viewers" -> e.viewers().clear();
            case "soil-chat-paper-muted" -> e.setCancelled(true);
        }
    }
    @EventHandler public void join(PlayerJoinEvent e) {
        var p=e.getPlayer();
        p.sendMessage(Component.text("WITNESS adventure " + p.getName(), NamedTextColor.GREEN));
        p.getScheduler().run(this, task -> {
            if (!Bukkit.isPrimaryThread()) throw new AssertionError("entity scheduler");
            p.sendActionBar(Component.text("WITNESS actionbar"));
            getLogger().info("WITNESS entity " + p.getName());
        }, null);
    }
}

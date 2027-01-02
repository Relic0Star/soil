package check.spigot;

import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

public final class SpigotCheck extends JavaPlugin {
    // A service call from a different plugin leaves the caller's context
    // loader in place. The declaration still belongs to this provider.
    public void declare(org.bukkit.permissions.Permission permission) {
        getServer().getPluginManager().addPermission(permission);
    }
    @Override public void onEnable() {
        if (!Bukkit.getPluginManager().isPluginEnabled("SoilWelcome")) throw new AssertionError("dependency order");
        new BukkitRunnable() {
            int runs;
            @Override public void run() {
                if (++runs==3) {
                    cancel();
                    getLogger().info("WITNESS three");
                } else if (runs>3) throw new AssertionError("cancel");
            }
        }.runTaskTimer(this, 1, 2);
    }
    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        var line = new TextComponent("WITNESS spigot " + s.getName());
        line.setColor(ChatColor.GREEN);
        s.spigot().sendMessage(line);
        return true;
    }
}

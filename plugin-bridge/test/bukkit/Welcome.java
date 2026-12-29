package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

public final class Welcome extends JavaPlugin implements Listener {
    private void owner() {
        if (!Bukkit.isPrimaryThread()) throw new AssertionError("owner");
    }
    @Override public void onLoad() {
        owner();
        if (getPlugin(getClass()) != this) throw new AssertionError("class loader");
        getLogger().info("WITNESS load");
    }
    @Override public void onEnable() {
        owner();
        saveDefaultConfig();
        if (!"Hello".equals(getConfig().getString("greeting"))) throw new AssertionError("configuration");
        getServer().getPluginManager().registerEvents(this, this);
        getCommand("soilhello").setExecutor(this);
        getCommand("soilhello").setTabCompleter((s,c,l,a) -> java.util.List.of("ping", "pong"));
        getServer().getScheduler().runTaskLater(this, () -> {
            owner();
            getLogger().info("WITNESS sync");
        }, 2);
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            if (Bukkit.isPrimaryThread()) throw new AssertionError("async owner");
            Bukkit.getScheduler().runTask(this, () -> {
                owner();
                getLogger().info("WITNESS async-to-owner");
            });
        });
        int n = getConfig().getInt("boots") + 1;
        getConfig().set("boots", n);
        saveConfig();
        getLogger().info("WITNESS enable " + n);
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String alias, String[] args) {
        owner();
        if (sender instanceof ConsoleCommandSender && args.length==1 && args[0].equals("checkEssentials")) {
            try {
                var plugin=Bukkit.getPluginManager().getPlugin("Essentials");
                var state=plugin.getClass().getMethod("getServerStateProvider").invoke(plugin);
                if (!Boolean.FALSE.equals(state.getClass().getMethod("isStopping").invoke(state)))
                    throw new AssertionError("server should be running");
                var provider=plugin.getClass().getMethod("getFormattedCommandAliasProvider").invoke(plugin);
                var sample=new FormattedCommandAlias("example",new String[]{"say $1"});
                var lines=provider.getClass().getMethod("createCommands",FormattedCommandAlias.class,
                        CommandSender.class,String[].class).invoke(provider,sample,sender,new String[]{"hello"});
                if (!java.util.List.of("say hello").equals(lines)) throw new AssertionError("alias expansion "+lines);
                sender.sendMessage("WITNESS Essentials running and alias expanded");
            } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        } else if (cmd.getName().equals("soiladmincheck")) {
            sender.sendMessage("WITNESS admin " + sender.getName());
        } else sender.sendMessage(getConfig().getString("greeting") + " " + sender.getName()
                + " " + String.join("|",args) + " online=" + Bukkit.getOnlinePlayers().size());
        return true;
    }
    @EventHandler public void join(PlayerJoinEvent event) {
        owner();
        var p = event.getPlayer();
        if (Bukkit.getPlayer(p.getUniqueId()) != p || !p.isOnline()) throw new AssertionError("identity");
        p.sendMessage("WITNESS join " + p.getName());
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        owner();
        getLogger().info("WITNESS quit " + event.getPlayer().getName());
    }
    @EventHandler(priority=EventPriority.LOWEST) public void protect(BlockBreakEvent event) {
        owner();
        if (event.getBlock().getX()==7) {
            event.setCancelled(true);
            getLogger().info("WITNESS protected " + event.getBlock().getType());
        }
    }
    @EventHandler(ignoreCancelled=true) public void ignored(BlockBreakEvent event) {
        if (event.getBlock().getX()==7) throw new AssertionError("cancelled event");
        getLogger().info("WITNESS allowed " + event.getBlock().getX());
    }
    @Override public void onDisable() {
        owner();
        getLogger().info("WITNESS disable");
    }
}

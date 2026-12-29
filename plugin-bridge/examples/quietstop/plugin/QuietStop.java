package example.quietstop;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.command.*;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Optional console command. Never intercept /stop or disconnect a player. */
public final class QuietStop extends JavaPlugin implements Listener {
    private final AtomicLong arrivals=new AtomicLong();
    private final QuietPeriod quiet=new QuietPeriod();
    private BukkitTask task;
    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this,this);
    }
    @EventHandler(priority=EventPriority.MONITOR)
    public void preLogin(AsyncPlayerPreLoginEvent event) {
        // Do not inspect the player or call into Bukkit on the login worker.
        arrivals.incrementAndGet();
    }
    @EventHandler(priority=EventPriority.MONITOR)
    public void join(PlayerJoinEvent event) { arrivals.incrementAndGet(); }
    private void cancel() {
        quiet.cancel();
        if (task!=null) task.cancel();
        task=null;
    }
    @Override public void onDisable() { cancel(); }
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if (!(sender instanceof ConsoleCommandSender)) {
            sender.sendMessage("SoilQuietStop requires the server console.");
            return true;
        }
        if (args.length!=1) return false;
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "cancel" -> {
                cancel();
                sender.sendMessage("SoilQuietStop cancelled.");
            }
            case "status" -> sender.sendMessage("SoilQuietStop "+(quiet.active()?"waiting.":"idle."));
            case "start" -> {
                if (quiet.active()) {
                    sender.sendMessage("SoilQuietStop already waiting.");
                    return true;
                }
                if (!getServer().getOnlinePlayers().isEmpty()) {
                    sender.sendMessage("SoilQuietStop refused: players online.");
                    return true;
                }
                quiet.start(System.nanoTime(),arrivals.get());
                try {
                    task=getServer().getScheduler().runTaskTimer(this,(Runnable)this::observe,1L,1L);
                } catch (RuntimeException | LinkageError failure) {
                    cancel();
                    throw failure;
                }
                sender.sendMessage("SoilQuietStop waiting for 60 ticks and 3 seconds.");
            }
            default -> { return false; }
        }
        return true;
    }
    private void observe() {
        var result=quiet.tick(System.nanoTime(),arrivals.get(),!getServer().getOnlinePlayers().isEmpty());
        if (result==QuietPeriod.Result.WAIT) return;
        cancel();
        if (result!=QuietPeriod.Result.READY) {
            getLogger().info("SoilQuietStop cancelled by login activity.");
            return;
        }
        if (getServer().getPluginCommand("stop")!=null) {
            getLogger().warning("SoilQuietStop refused a plugin command named stop.");
            return;
        }
        getLogger().info("SoilQuietStop quiet period complete, requesting normal shutdown.");
        if (!getServer().dispatchCommand(getServer().getConsoleSender(),"stop"))
            getLogger().warning("Server did not accept the stop command.");
    }
    @Override public List<String> onTabComplete(CommandSender sender,Command command,String alias,String[] args) {
        return sender instanceof ConsoleCommandSender && args.length==1
                ? List.of("start","cancel","status").stream().filter(k->k.startsWith(args[0])).toList() : List.of();
    }
}

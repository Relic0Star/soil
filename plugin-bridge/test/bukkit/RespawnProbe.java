package check.welcome;

import java.util.Objects;
import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;

/** A death replaces the native player but keeps the connection and Bukkit handle. */
final class RespawnProbe implements Listener {
    private static final String NAME="SoilAudience";
    private final Welcome plugin;
    private final CommandFilter commands=new CommandFilter();
    private Player tester,audience;
    private Location home;
    private boolean received,respawnComplete;

    RespawnProbe(Welcome plugin) { this.plugin=plugin; }
    private void witness(String stage) { plugin.getLogger().info("WITNESS respawn "+stage); }
    private boolean same(Player player) {
        return Bukkit.isPrimaryThread() && player==audience && player.isOnline() &&
                Bukkit.getPlayer(player.getUniqueId())==player && Bukkit.getPlayerExact(NAME)==player &&
                Bukkit.getPlayerExact("SoilTester")==tester;
    }
    // Listen only during this death. An explicit updateCommands would mask a
    // missing native refresh or add a second packet to the original connection.
    private final class CommandFilter implements Listener {
        void listen(boolean enabled) {
            if (enabled) Bukkit.getPluginManager().registerEvents(this,plugin);
            else HandlerList.unregisterAll(this);
            int count=0;
            for (var handler:PlayerCommandSendEvent.getHandlerList().getRegisteredListeners())
                if (handler.getListener()==this) count++;
            plugin.getLogger().info("WITNESS respawn-tree "+(enabled ? "attached " : "detached ")+count);
        }
        @EventHandler public void filter(PlayerCommandSendEvent event) {
            if (event.getPlayer()!=audience) return;
            var names=event.getCommands();
            String original=String.join(" ",new TreeSet<>(names));
            boolean removed=names.remove("list");
            plugin.getLogger().info("WITNESS respawn-tree filter same="+same(event.getPlayer())+
                    " sync="+!event.isAsynchronous()+" after="+respawnComplete+" removed="+removed+" roots="+original);
        }
    }
    // Keep the next tick and the independent logout test observable even when
    // the setter rejects the replacement player during the native callback.
    private static String read(Player player) {
        try { return Boolean.toString(player.isSleepingIgnored()); }
        catch (RuntimeException failure) { return "threw-"+failure.getClass().getName(); }
    }
    private static String write(Player player,boolean value) {
        try { player.setSleepingIgnored(value);return "ok"; }
        catch (RuntimeException failure) { return "threw-"+failure.getClass().getName(); }
    }
    @EventHandler public void command(PlayerCommandPreprocessEvent event) {
        String line=event.getMessage();
        if (!(line.equals("/soilhello respawnstart") || line.equals("/soilhello respawnend")) ||
                !event.getPlayer().getName().equals("SoilTester")) return;
        event.setCancelled(true);
        if (line.endsWith("end")) {
            if (home==null || event.getPlayer()!=tester) throw new AssertionError("Unexpected respawn cleanup");
            Bukkit.getScheduler().runTask(plugin,this::restore);
            return;
        }
        if (audience!=null || received) throw new AssertionError("Repeated respawn probe");
        tester=event.getPlayer();
        audience=Objects.requireNonNull(Bukkit.getPlayerExact(NAME));
        if (!same(audience) || tester.getWorld()!=audience.getWorld() || audience.getGameMode()!=GameMode.CREATIVE ||
                audience.isSleeping() || audience.isDead() || audience.getBedSpawnLocation()!=null)
            throw new AssertionError("Unexpected initial respawn session");
        home=audience.getLocation().clone();
        commands.listen(true);
        witness("armed ignored="+read(audience));
    }
    @EventHandler public void respawn(PlayerRespawnEvent event) {
        var player=event.getPlayer();
        if (audience==null || !player.getUniqueId().equals(audience.getUniqueId())) return;
        if (received) { witness("duplicate");return; }
        received=true;
        String initial=read(player);
        String set=write(player,true);
        String immediate=read(player);
        witness("event same="+same(player)+" reason="+event.getRespawnReason()+" initial="+initial+
                " set="+set+" immediate="+immediate);
        Bukkit.getScheduler().runTaskLater(plugin,()->{
            String held=read(player);
            String clear=write(player,false);
            witness("tick same="+same(player)+" held="+held+" clear="+clear+" ignored="+read(player));
        },1);
        respawnComplete=true;
    }
    private void restore() {
        commands.listen(false);
        var player=Objects.requireNonNull(Bukkit.getPlayerExact(NAME));
        // Retry cleanup after a failed tick, preserving the first result in the trace.
        if (!read(player).equals("false")) witness("retry clear="+write(player,false));
        boolean returned=player.teleport(home,TeleportCause.COMMAND) && player.getWorld()==home.getWorld() &&
                player.getLocation().distanceSquared(home)<1.0e-6;
        witness("restored same="+same(player)+" position="+returned+" ignored="+read(player));
        home=null;
        tester=audience=null;
    }
}

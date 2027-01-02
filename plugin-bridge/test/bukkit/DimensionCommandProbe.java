package check.welcome;

import java.util.TreeSet;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;

/** Observe both native dimension transfers on the original SoilTester connection. */
final class DimensionCommandProbe implements Listener {
    private static final UUID TESTER=UUID.fromString("5bdfd81d-9077-31af-9659-2b9583d43cf0");
    private static final String HOME="minecraft:overworld",NETHER="minecraft:the_nether";
    private final Welcome plugin;
    private final Player player;
    private final boolean reentry;
    private int changes,trees;

    private DimensionCommandProbe(Welcome plugin,Player player,boolean reentry) {
        this.plugin=plugin;
        this.player=player;
        this.reentry=reentry;
    }
    private static void require(boolean ok,String detail) {
        if (!ok) throw new AssertionError("Dimension command probe "+detail);
    }
    private void witness(String detail) {
        plugin.getLogger().info((reentry ? "WITNESS dimension reentry " : "WITNESS dimension commands ")+detail);
    }
    private void marker(String detail) {
        player.sendMessage((reentry ? "SoilDimensionReentry " : "SoilDimension ")+detail);
    }
    private String world() {
        var world=player.getWorld();
        require(Bukkit.isPrimaryThread() && Bukkit.getPlayer(TESTER)==player && player.isOnline() &&
                !player.isOp() && player.getGameMode()==GameMode.CREATIVE &&
                player.getLocation().getWorld()==world,"expected the same creative session");
        return world.getKey().toString();
    }
    private void registrations(int expected) {
        for (var list:new HandlerList[]{PlayerChangedWorldEvent.getHandlerList(),PlayerCommandSendEvent.getHandlerList(),
                PlayerCommandPreprocessEvent.getHandlerList(),PlayerQuitEvent.getHandlerList()}) {
            int count=0;
            for (var handler:list.getRegisteredListeners()) if (handler.getListener()==this) count++;
            require(count==expected,"listener count "+count);
        }
    }
    static void start(Welcome plugin,Player player) {
        start(plugin,player,false);
    }
    static void reenter(Welcome plugin,Player player) {
        start(plugin,player,true);
    }
    private static void start(Welcome plugin,Player player,boolean reentry) {
        require(Boolean.getBoolean("soilcheck.clicks") && !Bukkit.getOnlineMode() &&
                "127.0.0.1".equals(Bukkit.getIp()) && TESTER.equals(player.getUniqueId()) &&
                "SoilTester".equals(player.getName()),"expected disposable loopback fixture");
        var probe=new DimensionCommandProbe(plugin,player,reentry);
        require(HOME.equals(probe.world()),"expected overworld start");
        try {
            Bukkit.getPluginManager().registerEvents(probe,plugin);
            probe.registrations(1);
            probe.witness("armed "+HOME);
            probe.marker("armed");
            if (reentry) {
                player.updateCommands();
                probe.witness("returned "+probe.world()+" changes="+probe.changes+" trees="+probe.trees);
                probe.marker("returned");
            }
        } catch (RuntimeException | Error failure) {
            HandlerList.unregisterAll(probe);
            throw failure;
        }
    }

    @EventHandler public void changed(PlayerChangedWorldEvent event) {
        if (event.getPlayer()!=player) return;
        require(!event.isAsynchronous(),"asynchronous world change");
        var here=world();
        changes++;
        witness("changed "+event.getFrom().getKey()+" "+here);
        marker("changed "+here);
    }
    @EventHandler public void tree(PlayerCommandSendEvent event) {
        if (event.getPlayer()!=player) return;
        require(!event.isAsynchronous(),"asynchronous command tree");
        var here=world();
        var roots=event.getCommands();
        trees++;
        if (reentry && trees==1) {
            witness("outer "+here+" "+String.join(" ",new TreeSet<>(roots)));
            // The discarded graph still has list and loses its alias. Neither
            // decision can be inherited by the freshly merged Nether tree.
            require(HOME.equals(here) && changes==0 && roots.contains("list") && roots.remove("shellotest"),
                    "expected the original overworld graph");
            marker("outer");
            var nether=Bukkit.getWorlds().stream().filter(w->NETHER.equals(w.getKey().toString()))
                    .findFirst().orElseThrow();
            var from=player.getLocation();
            var destination=new Location(nether,7.5,160,0.5,from.getYaw(),from.getPitch());
            require(player.teleport(destination,TeleportCause.PLUGIN) && player.getWorld()==nether &&
                    player.getLocation().distanceSquared(destination)<1.0e-6,"synchronous callback teleport");
            witness("teleported "+world()+" changes="+changes+" trees="+trees);
            marker("teleported");
            return;
        }
        // Log the actual world and untouched roots, even when the native send was early.
        witness("filter "+here+" "+String.join(" ",new TreeSet<>(roots)));
        require(roots.contains("help") && roots.contains("soilhello") && roots.contains("list"),"missing root");
        if (NETHER.equals(here)) require(roots.remove("list"),"could not hide list");
        marker("filter "+here);
    }
    @EventHandler public void finish(PlayerCommandPreprocessEvent event) {
        if (event.getPlayer()!=player || !event.getMessage().equals("/soilhello dimensionprobe done")) return;
        event.setCancelled(true);
        HandlerList.unregisterAll(this);
        registrations(0);
        witness("detached "+world()+" changes="+changes+" trees="+trees);
        marker("detached");
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        if (event.getPlayer()==player) HandlerList.unregisterAll(this);
    }
}

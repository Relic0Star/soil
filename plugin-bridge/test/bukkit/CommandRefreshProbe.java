package check.welcome;

import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerLoginEvent;

/** Login, demotion and one bounded rebuild on the isolated SoilTester connection. */
final class CommandRefreshProbe implements Listener {
    private static final UUID TESTER=UUID.fromString("5bdfd81d-9077-31af-9659-2b9583d43cf0");
    private static final List<String> ADMIN=List.of("op","deop","give","gamemode","soiladmincheck");
    private final Welcome plugin;
    private Player player;
    private int calls;
    private boolean demoted,returned,flipping,queued;
    private String ordinaryRoots;

    private CommandRefreshProbe(Welcome plugin) { this.plugin=plugin; }
    private static void require(boolean ok,String message) {
        if (!ok) throw new AssertionError("Command refresh probe "+message);
    }
    private void witness(String stage) { plugin.getLogger().info("WITNESS command refresh "+stage); }

    static void install(Welcome plugin) {
        require(Boolean.getBoolean("soilcheck.clicks") && !Bukkit.getOnlineMode() &&
                "127.0.0.1".equals(Bukkit.getIp()),"expected disposable loopback server");
        var probe=new CommandRefreshProbe(plugin);
        Bukkit.getPluginManager().registerEvents(probe,plugin);
        probe.listen(true);
        probe.witness("login armed");
    }

    private void listen(boolean enabled) {
        if (enabled) Bukkit.getPluginManager().registerEvents(filter,plugin);
        else HandlerList.unregisterAll(filter);
        var handlers=PlayerCommandSendEvent.getHandlerList().getRegisteredListeners();
        require(enabled ? handlers.length==1 && handlers[0].getListener()==filter : handlers.length==0,
                "unexpected command listeners");
    }

    @EventHandler public void login(PlayerLoginEvent event) {
        var target=event.getPlayer();
        if (!TESTER.equals(target.getUniqueId()) || !"SoilTester".equals(target.getName())) return;
        require(Bukkit.isPrimaryThread() && player==null && !target.isOp() &&
                event.getAddress().isLoopbackAddress(),"login identity");
        player=target;
        // The early vanilla send has already been suppressed. No listener remains
        // by the time the bridge decides whether this connection needs a tree.
        listen(false);
        witness("login detached");
    }

    private void ordinary() {
        require(Bukkit.isPrimaryThread() && !player.isOp() && !player.hasPermission("soil.secret") &&
                Bukkit.getOnlinePlayers().size()==1 && Bukkit.getPlayer(TESTER)==player &&
                player.isOnline() && !player.isOp(),"expected sole non-operator");
    }

    private void release() {
        try { listen(false); }
        finally { player.setOp(false); }
    }

    @EventHandler public void command(PlayerCommandPreprocessEvent event) {
        if (event.getPlayer()!=player || !event.getMessage().equals("/soilhello treerefresh")) return;
        event.setCancelled(true);
        HandlerList.unregisterAll(this);
        ordinary();
        listen(true);
        try {
            player.sendMessage("SoilRefresh begin");
            // Both setOp calls invoke vanilla sendPlayerPermissionLevel. Never
            // request a manual refresh that could conceal a missing native send.
            player.setOp(true);
            require(demoted && calls==1,"missing demotion or synchronous reentry");
            ordinary();
            player.sendMessage("SoilRefresh returned");
            witness("returned");
            Bukkit.getScheduler().runTaskLater(plugin,this::finish,4L);
            returned=true;
        } finally {
            // Also restore the original state when the bridge misses the event
            // or catches a failed assertion inside it.
            if (!returned) release();
        }
    }

    private final Listener filter=new Listener() {
        @EventHandler public void tree(PlayerCommandSendEvent event) {
            // A Bukkit player lookup refreshes the wrapper's cached op flag.
            boolean op=event.getPlayer().isOp();
            require(player!=null && event.getPlayer()==player && Bukkit.isPrimaryThread() &&
                    !event.isAsynchronous() && Bukkit.getPlayer(TESTER)==player && player.isOp()==op,"tree session");
            var roots=event.getCommands();
            if (++calls==1) {
                require(!returned && op && roots.containsAll(ADMIN),"missing operator roots");
                witness("operator");
                player.setOp(false);
                require(!player.isOp() && calls==1,"recursive or missed demotion");
                ordinary();
                demoted=true;
                witness("demoted");
            } else if (calls==2) {
                require(returned && !op && ADMIN.stream().noneMatch(roots::contains),"stale rebuild");
                ordinary();
                ordinaryRoots=String.join(" ",new TreeSet<>(roots));
                witness("ordinary "+ordinaryRoots);
            } else if (calls==3) {
                require(flipping && !queued && !op && ordinaryRoots.equals(String.join(" ",new TreeSet<>(roots))),
                        "unexpected start of repeated permission changes");
                player.setOp(true);
                require(player.isOp() && calls==3,"recursive or missed promotion");
                witness("promoted");
            } else {
                require(calls==4 && queued && op && roots.containsAll(ADMIN),"unbounded or stale retry");
                player.setOp(false);
                require(!player.isOp() && calls==4,"recursive or missed second demotion");
                ordinary();
                witness("retry demoted");
            }
        }
    };

    private void finish() {
        listen(false);
        require(calls==2 && ordinaryRoots!=null,"missing deferred normal tree");
        ordinary();
        witness("restored");
        player.sendMessage("SoilRefresh restored");
        Bukkit.getScheduler().runTask(plugin,this::flip);
    }

    // Start at tick start so the permission retry can run at tick end. The
    // client sends no commands until the entire promotion window is over.
    private void flip() {
        ordinary();
        listen(true);
        try {
            flipping=true;
            player.sendMessage("SoilRefresh flips");
            player.updateCommands();
            require(player.isOp() && calls==3,"expected exactly one synchronous promotion");
            witness("promotion returned");
            player.sendMessage("SoilRefresh queued");
            Bukkit.getScheduler().runTaskLater(plugin,this::recover,4L);
            queued=true;
        } finally {
            if (!queued) release();
        }
    }

    private void recover() {
        // Keep the listener active for four tick ends. A third attempt must
        // fail the count even if it would only send an ordinary tree.
        try {
            require(calls==4 && !player.isOp(),"expected a single invalidated retry");
            ordinary();
        } finally { release(); }
        witness("settled");
        player.sendMessage("SoilRefresh update");
        player.updateCommands();
        require(calls==4,"filter left attached");
        ordinary();
        witness("recovered");
        player.sendMessage("SoilRefresh recovered");
    }
}

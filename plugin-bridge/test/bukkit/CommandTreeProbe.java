package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;

/** Scoped to the two explicit refreshes requested by command-tree-proof.mjs. */
final class CommandTreeProbe implements Listener {
    private static final String INVENTED="soil_tree_invented";
    private final Welcome plugin;
    private final Player player;
    private int calls;
    private boolean filtered,listed;

    private CommandTreeProbe(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
    }

    static void start(Welcome plugin,Player player) {
        var probe=new CommandTreeProbe(plugin,player);
        probe.checkPlayer();
        try {
            Bukkit.getPluginManager().registerEvents(probe,plugin);
            probe.checkRegistrations(1);
            player.sendMessage("SoilTree begin");
            player.updateCommands();
            require(probe.calls==1,"expected one synchronous event");
            probe.witness("filtered");
            player.sendMessage("SoilTree filtered");
            probe.filtered=true;
        } finally {
            if (!probe.filtered) HandlerList.unregisterAll(probe);
        }
    }

    private static void require(boolean ok,String detail) {
        if (!ok) throw new AssertionError("Command tree probe "+detail);
    }
    private void witness(String detail) { plugin.getLogger().info("WITNESS command tree "+detail); }
    private void checkPlayer() {
        require(Bukkit.isPrimaryThread() && player.getName().equals("SoilTester") &&
                Bukkit.getPlayer(player.getUniqueId())==player,"player session or thread");
    }
    private void checkRegistrations(int expected) {
        for (var list:new HandlerList[]{PlayerCommandSendEvent.getHandlerList(),
                PlayerCommandPreprocessEvent.getHandlerList()}) {
            int count=0;
            for (var handler:list.getRegisteredListeners()) if (handler.getListener()==this) count++;
            require(count==expected,"listener count "+count);
        }
    }

    @EventHandler
    public void filter(PlayerCommandSendEvent event) {
        if (event.getPlayer()!=player) return;
        require(++calls==1 && !event.isAsynchronous() && !filtered,"recursive or extra event");
        checkPlayer();
        var names=event.getCommands();
        require(names.contains("list") && names.contains("help") && !names.contains(INVENTED),"original roots");
        witness("filter "+names.size());
        require(names.remove("list"),"remove list");
        try {
            names.add(INVENTED);
        } catch (UnsupportedOperationException ignored) {
            // A remove-only collection can reject additions outright.
        }
        require(!names.contains("list") && names.contains("help"),"retained roots");
        player.updateCommands();
        require(calls==1,"nested refresh dispatched again");
        witness("nested returned");
    }

    @EventHandler(priority=EventPriority.MONITOR)
    public void command(PlayerCommandPreprocessEvent event) {
        if (event.getPlayer()!=player || !event.getMessage().equals("/list")) return;
        checkPlayer();
        require(filtered && !listed && !event.isCancelled() && !event.isAsynchronous(),"list command");
        listed=true;
        witness("execute list");
        // Let the native command send its result before the unfiltered refresh.
        Bukkit.getScheduler().runTask(plugin,()->{
            HandlerList.unregisterAll(this);
            checkRegistrations(0);
            checkPlayer();
            player.sendMessage("SoilTree restoring");
            player.updateCommands();
            require(calls==1,"event after unregister");
            witness("restored");
            player.sendMessage("SoilTree restored");
        });
    }
}

package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;

/** Two real sessions open the same block. Each event gets a fresh, short-lived snapshot. */
public final class NativeViewersProbe implements Listener {
    private static NativeViewersProbe active;
    private final Welcome plugin;
    private final Player tester,audience;
    private InventoryView previous;
    private Inventory previousTop;
    private int next;
    private boolean failed,testerOpen,audienceOpen;

    private NativeViewersProbe(Welcome plugin,Player tester,Player audience) {
        this.plugin=plugin;
        this.tester=tester;
        this.audience=audience;
    }
    public static void command(Welcome plugin,Player player,String[] args) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !Bukkit.isPrimaryThread() ||
                !player.getName().equals("SoilTester") || Bukkit.getPlayer(player.getUniqueId())!=player ||
                args.length!=2 || !args[0].equals("nativeviewers"))
            throw new AssertionError("Unexpected native viewers command or session");
        if (args[1].equals("setup")) {
            var audience=Bukkit.getPlayerExact("SoilAudience");
            if (active!=null || audience==null || audience==player) throw new AssertionError("Native viewers setup");
            var probe=new NativeViewersProbe(plugin,player,audience);
            active=probe;
            try { Bukkit.getPluginManager().registerEvents(probe,plugin); }
            catch (RuntimeException | Error failure) {
                try { probe.stop(); }
                catch (RuntimeException | Error cleanupFailure) { failure.addSuppressed(cleanupFailure); }
                throw failure;
            }
            probe.witness("ready");
            return;
        }
        var probe=active;
        boolean cleanup=args[1].equals("cleanup");
        if (cleanup && probe==null) {
            assertUnregistered(plugin);
            plugin.getLogger().info("CLEANUP nativeviewers inactive");
            return;
        }
        if (probe==null || probe.plugin!=plugin || probe.tester!=player)
            throw new AssertionError("Missing native viewers session");
        if (cleanup) {
            try { probe.stop(); }
            finally {
                try { if (probe.audienceOpen) probe.audience.closeInventory(); }
                finally { if (probe.testerOpen) player.closeInventory(); }
            }
            // Separate from the ordered success witnesses. The driver must not dismantle
            // the chest while a live callback or a pending close can still access it.
            plugin.getLogger().info("CLEANUP nativeviewers stopped and closed");
            return;
        }
        if (!args[1].equals("verify")) throw new IllegalArgumentException(args[1]);
        try {
            probe.require(probe.next==6,"missing or duplicate event");
            probe.retired();
        } finally { probe.stop(); }
        probe.witness("verified");
    }
    private static void assertUnregistered(Welcome plugin) {
        if (HandlerList.getRegisteredListeners(plugin).stream().anyMatch(entry->entry.getListener() instanceof NativeViewersProbe))
            throw new AssertionError("Native viewers listener still registered after cleanup");
    }
    private void stop() {
        HandlerList.unregisterAll(this);
        assertUnregistered(plugin);
        if (active==this) active=null;
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        if (event.getPlayer()==tester || event.getPlayer()==audience) stop();
    }
    @EventHandler public void disable(PluginDisableEvent event) {
        if (event.getPlugin()==plugin) stop();
    }
    private void witness(String step) { plugin.getLogger().info("WITNESS nativeviewers "+step); }
    private void require(boolean ok,String detail) {
        if (failed || !ok) {
            failed=true;
            throw new AssertionError("Native viewers step "+next+" "+detail);
        }
    }
    private boolean target(InventoryEvent event) {
        var view=event.getView();
        if (view.getPlayer()!=tester && view.getPlayer()!=audience || !view.getTitle().equals("Soil Viewers"))
            return false;
        var at=event.getInventory().getLocation();
        return at!=null && at.getWorld()==tester.getWorld() && at.getX()==8 && at.getY()==70 && at.getZ()==12;
    }
    private void retired() {
        if (previous==null) return;
        try { previous.getTopInventory();require(false,"previous view still active"); }
        catch (IllegalStateException expected) { }
        try { previousTop.getViewers();require(false,"previous top still active"); }
        catch (IllegalStateException expected) { }
    }
    private void observe(InventoryEvent event,Player actor,int count,String label) {
        retired();
        var view=event.getView();
        var top=event.getInventory();
        require(Bukkit.isPrimaryThread() && !event.isAsynchronous() && active==this &&
                Bukkit.getPlayer(tester.getUniqueId())==tester && Bukkit.getPlayer(audience.getUniqueId())==audience &&
                view.getPlayer()==actor && actor.getOpenInventory()==view && view.getBottomInventory()==actor.getInventory() &&
                view.getTopInventory()==top && top.getType()==InventoryType.CHEST && top.getSize()==27 &&
                view.getCursor().getType()==Material.AIR,"session, view or cursor");
        var viewers=top.getViewers();
        require(viewers.size()==count && viewers.stream().anyMatch(v->v==tester) &&
                (count==1 || viewers.stream().anyMatch(v->v==audience)),"wrong or duplicate viewers");
        try { viewers.set(0,viewers.get(0));require(false,"mutable viewers"); }
        catch (UnsupportedOperationException expected) { }
        var stack=top.getItem(0);
        require(next==5 ? stack==null && top.isEmpty() :
                stack!=null && stack.getType()==Material.DIAMOND && stack.getAmount()==3,"slot zero");
        previous=view;
        previousTop=top;
        next++;
        witness(label+" "+count);
    }
    @EventHandler public void open(InventoryOpenEvent event) {
        if (!target(event)) return;
        if (event.getPlayer()==tester) testerOpen=true;
        else audienceOpen=true;
        require(next<2 && !event.isCancelled(),"unexpected open");
        if (next==0) observe(event,tester,1,"tester open");
        else observe(event,audience,2,"audience open");
    }
    @EventHandler public void click(InventoryClickEvent event) {
        if (!target(event)) return;
        require((next==2 || next==4) && !event.isCancelled() && event.getWhoClicked()==tester &&
                event.getClickedInventory()==event.getInventory() && event.getRawSlot()==0 && event.getSlot()==0 &&
                event.getClick()==ClickType.SHIFT_LEFT && event.getAction()==InventoryAction.MOVE_TO_OTHER_INVENTORY,
                "unexpected click");
        if (next==2) {
            event.setCancelled(true);
            observe(event,tester,2,"tester denied");
        } else observe(event,tester,1,"tester allowed");
    }
    @EventHandler public void close(InventoryCloseEvent event) {
        if (!target(event)) return;
        if (event.getPlayer()==tester) testerOpen=false;
        else audienceOpen=false;
        require(next==3 || next==5,"unexpected close");
        if (next==3) observe(event,audience,2,"audience close");
        else observe(event,tester,1,"tester close");
    }
}

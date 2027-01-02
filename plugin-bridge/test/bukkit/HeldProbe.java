package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.inventory.ItemStack;

/** Registered only for the four actual selection changes in held-proof.mjs. */
final class HeldProbe implements Listener {
    private final Welcome plugin;
    private final Player player;
    private PlayerItemHeldEvent pending;
    private int calls;

    private HeldProbe(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
    }

    static void start(Welcome plugin,Player player) {
        var probe=new HeldProbe(plugin,player);
        probe.check(0);
        Bukkit.getPluginManager().registerEvents(probe,plugin);
        require(probe.registrations()==2,"missing listeners");
        probe.witness("armed");
    }

    static void forge(Welcome plugin,Player player) {
        var handlers=PlayerItemHeldEvent.getHandlerList();
        int slot=player.getInventory().getHeldItemSlot();
        require((slot==0 || slot==7) && handlers.getRegisteredListeners().length==0,"Forge selection setup");
        boolean resumed=slot==7;
        var observer=new Listener() {
            int calls;
            @EventHandler(priority=EventPriority.MONITOR)
            public void selection(PlayerItemHeldEvent event) {
                if (event.getPlayer()!=player) return;
                int from=event.getPreviousSlot(),to=event.getNewSlot();
                require(Bukkit.isPrimaryThread() && !event.isCancelled() &&
                        player.getInventory().getHeldItemSlot()==from,"Forge slot preflight");
                plugin.getLogger().info("WITNESS forge held "+from+" "+to);
                // Leave no listener between the second 0 -> 2 decision and
                // the item's silent onStopUsing edit. The client rearms at 7.
                if (++calls==(resumed ? 2 : 3)) {
                    require(from==0 && to==2,"Forge selection detach point");
                    HandlerList.unregisterAll(this);
                    require(handlers.getRegisteredListeners().length==0,"Forge listener still active");
                    plugin.getLogger().info("WITNESS forge held "+(resumed ? "detached" : "paused"));
                }
            }
        };
        Bukkit.getPluginManager().registerEvents(observer,plugin);
        require(handlers.getRegisteredListeners().length==1 && handlers.getRegisteredListeners()[0].getListener()==observer,
                "expected one Forge selection listener");
        plugin.getLogger().info("WITNESS forge held "+(resumed ? "resumed" : "armed"));
    }

    private int registrations() {
        int count=0;
        for (var handler:PlayerItemHeldEvent.getHandlerList().getRegisteredListeners())
            if (handler.getListener()==this) count++;
        return count;
    }
    private static void require(boolean ok,String detail) {
        if (!ok) throw new AssertionError("Held item probe "+detail);
    }
    private void witness(String detail) { plugin.getLogger().info("WITNESS held "+detail); }

    private static void item(ItemStack stack,int slot) {
        var kind=switch (slot) {
            case 0 -> Material.PAPER;
            case 2 -> Material.FEATHER;
            case 5 -> Material.FLINT;
            case 8 -> Material.BONE;
            default -> throw new AssertionError("Unexpected fixture slot "+slot);
        };
        require(stack!=null && stack.getType()==kind && stack.getAmount()==slot+2,"contents of slot "+slot);
    }
    private void check(int selected) {
        require(Bukkit.isPrimaryThread() && player.getName().equals("SoilTester") &&
                Bukkit.getPlayer(player.getUniqueId())==player && player.getGameMode()==GameMode.CREATIVE,"player session");
        var inv=player.getInventory();
        require(inv.getHeldItemSlot()==selected,"selection "+selected);
        item(inv.getItemInMainHand(),selected);
        for (int slot:new int[]{0,2,5,8}) item(inv.getItem(slot),slot);
    }

    @EventHandler(priority=EventPriority.LOWEST)
    public void before(PlayerItemHeldEvent event) {
        if (event.getPlayer()!=player) return;
        int step=++calls;
        int from=switch (step) {
            case 1,2 -> 0;
            case 3 -> 2;
            case 4 -> 8;
            default -> throw new AssertionError("Extra held item event");
        };
        int to=step<=2 ? 2 : 5;
        require(pending==null && !event.isAsynchronous() && !event.isCancelled() &&
                event.getPreviousSlot()==from && event.getNewSlot()==to,"event order or slots");
        check(from);
        pending=event;
        witness(step+" before "+from+" "+to);
        if (step==1) event.setCancelled(true);
        if (step==3) player.getInventory().setHeldItemSlot(8);
    }

    @EventHandler(priority=EventPriority.MONITOR)
    public void after(PlayerItemHeldEvent event) {
        if (event.getPlayer()!=player) return;
        int step=calls;
        require(event==pending && event.isCancelled()==(step==1),"monitor order or cancellation");
        int current=step==3 ? 8 : event.getPreviousSlot();
        check(current);
        witness(step+" monitor "+current+" "+(event.isCancelled() ? "cancel" : "allow"));
        int selected=event.isCancelled() || step==3 ? current : event.getNewSlot();
        Bukkit.getScheduler().runTask(plugin,()->{
            require(pending==event && calls==step,"overlapping or recursive selection");
            check(selected);
            pending=null;
            witness(step+" after "+selected);
            if (step==4) {
                HandlerList.unregisterAll(this);
                require(registrations()==0,"listeners still active");
                witness("detached");
            }
        });
    }
}

package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** The driver sends the next F key only after the previous next-tick observation. */
final class SwapProbe implements Listener {
    private final Welcome plugin;
    private Player session;
    private PlayerSwapHandItemsEvent pending;
    private String original;
    private int calls;
    private Inventory top;
    private InventoryView window;
    private boolean windowSwap;

    SwapProbe(Welcome plugin) { this.plugin=plugin; }

    private static void require(boolean ok,String detail) {
        if (!ok) throw new AssertionError("Hand swap probe "+detail);
    }
    private void witness(String text) { plugin.getLogger().info("WITNESS hand swap "+text); }
    private void windowWitness(String text) { plugin.getLogger().info("WITNESS window swap "+text); }

    private static String item(ItemStack stack) {
        if (stack==null || stack.getType().isAir()) return "empty";
        boolean flint=stack.getType()==Material.FLINT;
        require((flint || stack.getType()==Material.FEATHER) && stack.getAmount()>0,"unexpected stack");
        var meta=stack.getItemMeta();
        require(meta!=null && meta.hasCustomModelData() && meta.getCustomModelData()==(flint ? 731 : 732) &&
                meta.getAsString().contains(flint ? "soil_swap:91s" : "soil_swap:92s"),"lost or changed tag");
        return (flint ? "flint" : "feather")+stack.getAmount();
    }

    private static String targets(PlayerSwapHandItemsEvent event) {
        return item(event.getMainHandItem())+" "+item(event.getOffHandItem());
    }

    // Keep checking slot zero when the listener deliberately selects an empty slot.
    private String hands(Player player,int selected) {
        require(Bukkit.isPrimaryThread() && session==player && Bukkit.getPlayer(player.getUniqueId())==player &&
                player.getGameMode()==GameMode.SURVIVAL,"session or game mode");
        var inv=player.getInventory();
        var first=item(inv.getItem(0));
        var off=item(inv.getItem(40));
        require(inv.getHeldItemSlot()==selected && inv.getItem(1)==null &&
                item(inv.getItemInMainHand()).equals(selected==0 ? first : "empty") &&
                item(inv.getItemInOffHand()).equals(off),"selected slot or hand mismatch");
        return first+" "+off;
    }

    @EventHandler(priority=EventPriority.LOWEST)
    public void before(PlayerSwapHandItemsEvent event) {
        var player=event.getPlayer();
        if (!player.getName().equals("SoilTester")) return;
        var at=player.getLocation();
        if (at.getBlockX()!=29 || at.getBlockY()!=64 || at.getBlockZ()!=25) return;
        if (window!=null) {
            require(!windowSwap && pending==null && !event.isAsynchronous() && !event.isCancelled(),
                    "unexpected window action");
            windowSwap=true;
            pending=event;
            String before=windowHands(player);
            require(before.equals("feather3 flint4") && targets(event).equals("flint4 feather3"),"window targets");
            windowWitness("before "+before+" to "+targets(event));
            var edited=event.getOffHandItem().clone();
            edited.setAmount(2);
            event.setOffHandItem(edited);
            return;
        }
        if (session==null) session=player;
        int step=++calls;
        require(step<=7 && pending==null && !event.isAsynchronous() && !event.isCancelled(),"unexpected callback");
        pending=event;
        original=hands(player,0);
        var inv=player.getInventory();
        String proposed=targets(event);
        require(proposed.equals(item(inv.getItemInOffHand())+" "+item(inv.getItemInMainHand())),"target direction");
        witness(step+" before "+original+" to "+proposed);
        if (step==1) event.setCancelled(true);
        if (step==3) {
            var edited=event.getMainHandItem().clone();
            edited.setAmount(4);
            event.setMainHandItem(edited);
        }
        if (step==4) inv.setHeldItemSlot(1);
    }

    @EventHandler(priority=EventPriority.MONITOR)
    public void after(PlayerSwapHandItemsEvent event) {
        if (pending!=event) return;
        int step=calls,selected=step==4 ? 1 : 0;
        var player=event.getPlayer();
        if (window!=null) {
            require(windowSwap && !event.isCancelled() && windowHands(player).equals("feather3 flint4") &&
                    targets(event).equals("flint4 feather2"),"window edit");
            windowWitness("monitor edit "+targets(event));
            pending=null;
            Bukkit.getScheduler().runTask(plugin,()->windowWitness("after "+windowHands(player)));
            return;
        }
        require(event.isCancelled()==(step==1) && hands(player,selected).equals(original),"premature inventory edit");
        String decision=switch(step) {
            case 1 -> "cancel";
            case 3 -> "edit";
            case 4 -> "switch";
            default -> "allow";
        };
        witness(step+" monitor "+decision+" "+targets(event));
        pending=null;
        Bukkit.getScheduler().runTask(plugin,()->{
            require(calls==step && pending==null,"overlapping actions");
            witness(step+" after "+selected+" "+hands(player,selected));
            // Give the player's own inventory a full tick to finish the seventh swap.
            if (step==7) Bukkit.getScheduler().runTask(plugin,()->openWindow(player));
        });
    }

    private void openWindow(Player player) {
        require(window==null && calls==7 && pending==null && hands(player,0).equals("empty flint4"),"window setup");
        top=Bukkit.createInventory(null,9,"Soil Window Swap");
        window=player.openInventory(top);
        windowWitness("open "+windowHands(player));
    }

    private String windowHands(Player player) {
        require(window!=null && player.getOpenInventory()==window && window.getTopInventory()==top &&
                top.getType()==InventoryType.CHEST && top.getSize()==9 && top.isEmpty() &&
                item(window.getCursor()).equals("empty") &&
                item(window.getItem(36)).equals(item(player.getInventory().getItemInMainHand())),
                "window identity, contents or cursor");
        return hands(player,0);
    }

    @EventHandler public void close(InventoryCloseEvent event) {
        if (top==null || event.getInventory()!=top) return;
        require(event.getView()==window && event.getPlayer()==session && !event.isAsynchronous() &&
                top.isEmpty() && item(window.getCursor()).equals("empty"),"window close");
        windowWitness("close "+hands(session,0));
        window=null;
        top=null;
    }
}

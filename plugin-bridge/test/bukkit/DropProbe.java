package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.ItemStack;

/** Five hotbar actions. The driver waits for the next-tick check before sending another. */
final class DropProbe implements Listener {
    private final Welcome plugin;
    private Player session;
    private PlayerDropItemEvent pending;
    private int calls;

    DropProbe(Welcome plugin) { this.plugin=plugin; }

    private static void require(boolean condition,String detail) {
        if (!condition) throw new AssertionError("Hotbar drop "+detail);
    }
    private static void stack(ItemStack value,int count) {
        require(count==0 ? value==null :
                value!=null && value.getType()==Material.RABBIT_FOOT && value.getAmount()==count,
                "expected "+count+" rabbit feet");
    }
    private void checkPlayer(Player player) {
        require(Bukkit.isPrimaryThread() && session==player && Bukkit.getPlayer(player.getUniqueId())==player &&
                player.getGameMode()==GameMode.SURVIVAL,"player session");
    }
    private void witness(String text) { plugin.getLogger().info("WITNESS hotbar drop "+text); }

    @EventHandler(priority=EventPriority.LOWEST)
    public void before(PlayerDropItemEvent event) {
        var player=event.getPlayer();
        if (!player.getName().equals("SoilTester") || event.getItemDrop().getItemStack().getType()!=Material.RABBIT_FOOT)
            return;
        if (session==null) session=player;
        checkPlayer(player);
        int step=++calls;
        require(step<=5 && pending==null && !event.isAsynchronous() && !event.isCancelled(),"unexpected callback");
        pending=event;
        var inventory=player.getInventory();
        int held=step<=2 ? 5 : 4;
        int offered=step<=2 ? 1 : 4;
        require(inventory.getHeldItemSlot()==0 && inventory.getItem(1)==null,"initial selection");
        stack(inventory.getItemInMainHand(),held);
        var copy=event.getItemDrop().getItemStack();
        stack(copy,offered);
        copy.setAmount(13);
        stack(event.getItemDrop().getItemStack(),offered);
        stack(inventory.getItem(0),held);
        if (step==1 || step==3) event.setCancelled(true);
        if (step==4) inventory.setHeldItemSlot(1);
        witness(step+" before "+held+" "+offered);
    }

    @EventHandler(priority=EventPriority.MONITOR)
    public void after(PlayerDropItemEvent event) {
        if (event!=pending) return;
        int step=calls;
        var player=event.getPlayer();
        checkPlayer(player);
        require(event.isCancelled()==(step==1 || step==3),"cancellation at monitor");
        require(player.getInventory().getHeldItemSlot()==(step==4 ? 1 : 0),"selection at monitor");
        stack(player.getInventory().getItem(0),step<=2 ? 5 : 4);
        Item item=event.getItemDrop();
        stack(item.getItemStack(),step<=2 ? 1 : 4);
        pending=null;
        witness(step+" monitor "+(event.isCancelled() ? "cancel" : step==4 ? "switch" : "allow"));
        Bukkit.getScheduler().runTask(plugin,()->{
            checkPlayer(player);
            require(step==calls && pending==null,"overlapping actions");
            try {
                item.getItemStack();
                throw new AssertionError("Drop item remained readable after dispatch");
            } catch (IllegalStateException retired) {
                // The event's detached item is valid only during synchronous dispatch.
            }
            var inventory=player.getInventory();
            require(inventory.getHeldItemSlot()==(step==4 ? 1 : 0) && inventory.getItem(1)==null,"final selection");
            int remaining=step==1 ? 5 : step==5 ? 0 : 4;
            stack(inventory.getItem(0),remaining);
            witness(step+" retired "+remaining);
        });
    }
}

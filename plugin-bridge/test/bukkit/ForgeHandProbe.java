package check.welcome;

import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;

/** Only the edited F and both Q events reach Bukkit. The vetoed and oversized swaps stay native. */
final class ForgeHandProbe implements Listener {
    private final Welcome plugin;
    private Player player;
    private PlayerSwapHandItemsEvent swap;
    private PlayerDropItemEvent drop;
    private int swaps,drops,completed;

    ForgeHandProbe(Welcome plugin) { this.plugin=plugin; }
    private static void require(boolean condition,String detail) {
        if (!condition) throw new AssertionError("Forge hand probe "+detail);
    }
    private void witness(String line) { plugin.getLogger().info("WITNESS forge hands "+line); }
    private static boolean here(Player actor) {
        if (!actor.getName().equals("SoilTester")) return false;
        var at=actor.getLocation();
        return at.getBlockX()==22 && at.getBlockY()==64 && at.getBlockZ()==30;
    }
    private static void stack(ItemStack value,Material type,int count,int marker,int model) {
        require(value!=null && value.getType()==type && value.getAmount()==count,"stack "+type+" "+count);
        var meta=value.getItemMeta();
        require(meta!=null && meta.hasCustomModelData() && meta.getCustomModelData()==model &&
                meta.getAsString().contains("soil_forge_hands:"+marker+"s"),"model or custom short");
    }
    private String hands(boolean swapped,int count) {
        require(Bukkit.isPrimaryThread() && here(player) && Bukkit.getPlayer(player.getUniqueId())==player &&
                player.getGameMode()==GameMode.SURVIVAL,"session");
        var inv=player.getInventory();
        var main=inv.getItemInMainHand();
        var off=inv.getItemInOffHand();
        require(inv.getHeldItemSlot()==0 && main.equals(inv.getItem(0)) && off.equals(inv.getItem(40)),"selection");
        if (swapped) {
            stack(main,Material.COPPER_INGOT,count,102,813);
            stack(off,Material.GOLD_NUGGET,4,101,814);
        } else {
            stack(main,Material.GOLD_NUGGET,5,101,811);
            stack(off,Material.COPPER_INGOT,3,102,812);
        }
        return main.getAmount()+" "+off.getAmount();
    }
    private void notifyMod(String step) {
        var message=(step+" "+player.getUniqueId()).getBytes(StandardCharsets.UTF_8);
        try {
            require(Arrays.equals(message,Soil.plugin(plugin).call("mod:soilcheck/handmonitor",message)),"stage reply");
        } catch (Exception failure) { throw new IllegalStateException("Forge hand monitor failed",failure); }
    }
    private void monitor(String step) {
        notifyMod(step);
        int current=drops;
        Bukkit.getScheduler().runTask(plugin,()->{
            require(drops==current && completed==current && swap==null && drop==null,"overlapping actions");
            witness(step+" after "+hands(true,current==2 ? 1 : 2));
            completed++;
        });
    }
    @EventHandler public void pearls(PlayerCommandPreprocessEvent event) {
        if (!event.getMessage().equals("/soilhello handoverflow") || !here(event.getPlayer())) return;
        event.setCancelled(true);
        require(event.getPlayer()==player && completed==3 && swaps==1 && drops==2 &&
                player.getInventory().isEmpty(),"pearl setup");
        notifyMod("pearls");
        player=null;
    }
    @EventHandler(priority=EventPriority.LOWEST) public void beforeSwap(PlayerSwapHandItemsEvent event) {
        if (!here(event.getPlayer())) return;
        // Leave an unexpected oversized proposal untouched. A failing listener
        // would itself veto the exchange and obscure a read-only regression.
        if (completed==3) { witness("unexpected oversized swap");return; }
        require(++swaps==1 && completed==0 && !event.isCancelled() && !event.isAsynchronous(),"unexpected F");
        player=event.getPlayer();
        swap=event;
        hands(false,5);
        var main=event.getMainHandItem();
        var off=event.getOffHandItem();
        stack(main,Material.COPPER_INGOT,2,102,813);
        stack(off,Material.GOLD_NUGGET,5,101,811);
        witness("swap before "+main.getAmount()+" "+off.getAmount());
        var target=off.clone();
        target.setAmount(4);
        var meta=target.getItemMeta();
        meta.setCustomModelData(814);
        require(target.setItemMeta(meta),"edit target metadata");
        event.setOffHandItem(target);
    }
    @EventHandler(priority=EventPriority.MONITOR) public void afterSwap(PlayerSwapHandItemsEvent event) {
        if (event!=swap) return;
        require(!event.isCancelled(),"Bukkit swap cancelled");
        hands(false,5);
        stack(event.getMainHandItem(),Material.COPPER_INGOT,2,102,813);
        stack(event.getOffHandItem(),Material.GOLD_NUGGET,4,101,814);
        witness("swap monitor "+event.getMainHandItem().getAmount()+" "+event.getOffHandItem().getAmount());
        swap=null;
        monitor("swap");
    }
    @EventHandler(priority=EventPriority.LOWEST) public void beforeDrop(PlayerDropItemEvent event) {
        if (!here(event.getPlayer())) return;
        require(player==event.getPlayer() && ++drops<=2 && completed==drops && drop==null &&
                !event.isAsynchronous() && !event.isCancelled(),"unexpected Q");
        drop=event;
        hands(true,2);
        var item=event.getItemDrop().getItemStack();
        stack(item,Material.COPPER_INGOT,1,102,813);
        witness("drop"+drops+" before "+player.getInventory().getItemInMainHand().getAmount()+" "+item.getAmount());
    }
    @EventHandler(priority=EventPriority.MONITOR) public void afterDrop(PlayerDropItemEvent event) {
        if (event!=drop) return;
        require(!event.isCancelled(),"Bukkit drop cancelled");
        hands(true,2);
        stack(event.getItemDrop().getItemStack(),Material.COPPER_INGOT,1,102,813);
        witness("drop"+drops+" monitor allow");
        drop=null;
        monitor("drop"+drops);
    }
}

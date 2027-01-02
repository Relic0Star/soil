package check.welcome;

import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** A synchronous mod callback refills the slot while vanilla is still handling Q. */
final class RefillMenu implements Listener {
    private final Welcome plugin;
    final Player player;
    private final Inventory top;
    private InventoryView view;
    private Soil.Subscription route;
    private int opens,closes,clicks,refills;

    RefillMenu(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
        top=Bukkit.createInventory(null,9,"Soil Refill");
        top.setItem(0,new ItemStack(Material.PRISMARINE_CRYSTALS));
        Bukkit.getPluginManager().registerEvents(this,plugin);
    }
    private void witness(String step) { plugin.getLogger().info("WITNESS refill "+step); }
    private void checkPlayer(Player actor) {
        if (!Bukkit.isPrimaryThread() || actor!=player || Bukkit.getPlayer(player.getUniqueId())!=player ||
                player.getGameMode()!=GameMode.SURVIVAL || !player.getInventory().isEmpty())
            throw new AssertionError("Unexpected refill player or inventory");
    }
    private void one() {
        var item=top.getItem(0);
        if (item==null || item.getType()!=Material.PRISMARINE_CRYSTALS || item.getAmount()!=1)
            throw new AssertionError("Expected one crystal in slot zero");
        for (int i=1;i<top.getSize();i++) if (top.getItem(i)!=null)
            throw new AssertionError("Unexpected refill slot "+i);
    }
    void open(Player actor) {
        checkPlayer(actor);
        if (opens!=closes || opens>=2 || !top.getViewers().isEmpty()) throw new AssertionError("Refill order");
        one();
        view=player.openInventory(top);
        if (view==null || view.getTopInventory()!=top || view.getCursor().getType()!=Material.AIR)
            throw new AssertionError("Refill view");
        if (++opens==1) route=Soil.plugin(plugin).listen("refill",this::add);
        witness("open "+opens);
    }
    @EventHandler(priority=EventPriority.MONITOR) public void drop(InventoryClickEvent event) {
        if (event.getInventory()!=top) return;
        checkPlayer(player);
        if (++clicks!=1 || opens!=1 || closes!=0 || event.getView()!=view || event.isCancelled() ||
                event.getClick()!=ClickType.DROP || event.getAction()!=InventoryAction.DROP_ONE_SLOT ||
                event.getRawSlot()!=0 || event.getWhoClicked()!=player || event.getCursor().getType()!=Material.AIR)
            throw new AssertionError("Unexpected refill drop");
        one();
        witness("drop 0");
    }
    private byte[] add(String sender,byte[] data) {
        checkPlayer(player);
        if (!sender.equals("mod:soilcheck") || !new String(data,StandardCharsets.UTF_8).equals(player.getUniqueId().toString()) ||
                ++refills!=1 || opens!=1 || closes!=0 || clicks!=1 || player.getOpenInventory()!=view ||
                view.getCursor().getType()!=Material.AIR) throw new AssertionError("Unexpected refill callback");
        var old=top.getItem(0);
        int balance=old==null ? 0 : old.getAmount();
        witness("balance "+balance);
        if (balance!=0 || !top.isEmpty() || top.firstEmpty()!=0) throw new AssertionError("Stale toss balance");
        if (!top.addItem(new ItemStack(Material.PRISMARINE_CRYSTALS,1)).isEmpty())
            throw new AssertionError("Refill rejected");
        one();
        witness("added 1");
        return new byte[]{1};
    }
    @EventHandler(priority=EventPriority.MONITOR) public void closed(InventoryCloseEvent event) {
        if (event.getInventory()!=top) return;
        checkPlayer(player);
        if (++closes!=opens || refills!=1 || event.getView()!=view || event.getPlayer()!=player ||
                view.getCursor().getType()!=Material.AIR) throw new AssertionError("Unexpected refill close");
        one();
        if (route!=null) { route.close();route=null; }
        view=null;
        witness("close "+closes);
    }
    void finish(Player actor) {
        checkPlayer(actor);
        if (opens!=2 || closes!=2 || clicks!=1 || refills!=1 || route!=null || !top.getViewers().isEmpty())
            throw new AssertionError("Incomplete refill sequence");
        one();
        stop();
        new HotCloseController(plugin,player);
        witness("done");
    }
    void stop() {
        if (route!=null) { route.close();route=null; }
        HandlerList.unregisterAll(this);
    }
}

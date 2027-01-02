package check.paper;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** The menu owner is stopped by another plugin inside Forge's Close event. */
final class HotCloseMenu implements Listener {
    private final PaperCheck plugin;
    private Player player;
    private Inventory top;
    private InventoryView view;
    private ItemStack[] saved;
    private int clicks;
    private int settled;

    HotCloseMenu(PaperCheck plugin) { this.plugin=plugin; }
    private void witness(String step) { plugin.getLogger().info("WITNESS hotclose "+step); }
    boolean enable() {
        Bukkit.getPluginManager().registerEvents(this,plugin);
        if (saved==null) return false;
        checkSaved();
        witness("enabled");
        return true;
    }
    private void checkPlayer(Player actor) {
        if (!Bukkit.isPrimaryThread() || actor!=player || Bukkit.getPlayer(player.getUniqueId())!=player ||
                player.getGameMode()!=GameMode.SURVIVAL || !player.getInventory().isEmpty())
            throw new AssertionError("Unexpected hot close player or inventory");
    }
    private void checkSaved() {
        if (saved.length!=9 || !new ItemStack(Material.RABBIT_HIDE,3).equals(saved[1]))
            throw new AssertionError("Missing untouched stack in saved menu");
        for (int i=0;i<saved.length;i++) if (i!=1 && saved[i]!=null)
            throw new AssertionError("Stale saved item in slot "+i+": "+saved[i]);
    }
    @EventHandler public void command(PlayerCommandPreprocessEvent event) {
        if (!event.getMessage().equals("/soilhello hotclose") || !event.getPlayer().getName().equals("SoilTester")) return;
        event.setCancelled(true);
        if (player==null) player=event.getPlayer();
        checkPlayer(event.getPlayer());
        if (top!=null || view!=null) throw new AssertionError("Duplicate hot close open");
        top=Bukkit.createInventory(null,9,"Soil Hot Close");
        if (saved==null) {
            top.setItem(0,new ItemStack(Material.NAUTILUS_SHELL));
            top.setItem(1,new ItemStack(Material.RABBIT_HIDE,3));
        } else {
            checkSaved();
            top.setContents(saved);
        }
        view=player.openInventory(top);
        if (view==null || view.getTopInventory()!=top || view.getCursor().getType()!=Material.AIR)
            throw new AssertionError("Missing hot close view");
        witness(saved==null ? "open" : "restored");
    }
    @EventHandler(priority=EventPriority.MONITOR) public void drop(InventoryClickEvent event) {
        if (view==null || event.getView()!=view) return;
        checkPlayer(player);
        if (++clicks!=1 || event.getInventory()!=top || event.isCancelled() || event.getWhoClicked()!=player ||
                event.getRawSlot()!=0 || event.getClick()!=ClickType.DROP || event.getAction()!=InventoryAction.DROP_ONE_SLOT ||
                event.getCursor().getType()!=Material.AIR || !new ItemStack(Material.NAUTILUS_SHELL).equals(event.getCurrentItem()))
            throw new AssertionError("Unexpected hot close drop");
        witness("drop");
    }
    void save() {
        if (top==null) return;
        // Read first, before any other API call can refresh this inventory. A
        // later LOWEST close cannot repair the detached onDisable snapshot.
        saved=top.getContents();
        witness("saved "+(saved[0]==null ? 0 : saved[0].getAmount())+" "+(saved[1]==null ? 0 : saved[1].getAmount()));
        if (plugin.isEnabled() || clicks!=1 || settled!=1 || top.getItem(0)!=null)
            throw new AssertionError("Incorrect hot close owner or stale slot");
        checkSaved();
        checkPlayer(player);
        top=null;
        view=null;
    }
    @EventHandler(priority=EventPriority.MONITOR) public void closed(InventoryCloseEvent event) {
        if (view==null || event.getView()!=view) return;
        checkPlayer(player);
        if (saved==null) {
            if (++settled!=1 || !plugin.isEnabled() || event.getInventory()!=top || event.getPlayer()!=player)
                throw new AssertionError("Owner must receive exactly one close before disable");
            return;
        }
        if (event.getInventory()!=top || event.getPlayer()!=player || view.getCursor().getType()!=Material.AIR ||
                !java.util.Arrays.equals(saved,top.getContents())) throw new AssertionError("Incorrect restored contents");
        HandlerList.unregisterAll(this);
        player=null;
        view=null;
        top=null;
        saved=null;
        witness("closed");
    }
}

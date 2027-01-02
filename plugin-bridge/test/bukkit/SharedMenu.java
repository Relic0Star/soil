package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** Two clients share one top inventory but keep separate views and cursors. */
final class SharedMenu implements Listener {
    private static final String TITLE="Soil Shared";
    private static final int[] SLOTS={0,1,3,1};
    private final Welcome plugin;
    final Player tester,audience;
    private final InventoryView[] views=new InventoryView[2];
    private Inventory top;
    private int opens,clicks,closes;
    private boolean finishing;
    private Throwable failure;

    SharedMenu(Welcome plugin,Player tester,Player audience) {
        this.plugin=plugin;
        this.tester=tester;
        this.audience=audience;
    }
    private void witness(String stage) { plugin.getLogger().info("WITNESS shared "+stage); }
    private void require(boolean valid,String message) {
        if (failure!=null) throw new AssertionError("Earlier shared menu event failed",failure);
        if (!valid) throw new AssertionError("Shared menu "+message);
    }
    private void item(ItemStack stack,Material expected) {
        if (expected==null) require(stack==null,"expected an empty top slot");
        else {
            require(stack!=null && stack.getType()==expected,"expected "+expected);
            if (expected!=Material.AIR)
                require(stack.getAmount()==(expected==Material.COPPER_INGOT ? 4 : 2),"wrong stack size for "+expected);
        }
    }
    // Click events expose the state before vanilla applies the current action.
    private void contents() {
        for (int i=0;i<18;i++) {
            if ((i==0 && clicks==0) || (i==3 && clicks>=3)) item(top.getItem(i),Material.COPPER_INGOT);
            else if (i==1 && (clicks<2 || clicks==4)) item(top.getItem(i),Material.IRON_INGOT);
            else item(top.getItem(i),null);
        }
    }
    private void cursor(Player player,InventoryView view,Material expected) {
        require(player.getOpenInventory()==view && view.getTopInventory()==top,"wrong active view for "+player.getName());
        item(player.getItemOnCursor(),expected);
        item(view.getCursor(),expected);
    }
    private void both() {
        var viewers=top.getViewers();
        require(viewers.size()==2 && viewers.contains(tester) && viewers.contains(audience) && views[0]!=views[1],
                "expected two independent views");
        cursor(tester,views[0],clicks==1 || clicks==2 ? Material.COPPER_INGOT : Material.AIR);
        cursor(audience,views[1],clicks==2 || clicks==3 ? Material.IRON_INGOT : Material.AIR);
        contents();
    }
    void open() {
        require(Bukkit.isPrimaryThread() && top==null && tester!=audience &&
                tester.getName().equals("SoilTester") && audience.getName().equals("SoilAudience"),"unexpected opening pair");
        top=Bukkit.createInventory(null,18,TITLE);
        top.setItem(0,new ItemStack(Material.COPPER_INGOT,4));
        top.setItem(1,new ItemStack(Material.IRON_INGOT,2));
        Bukkit.getPluginManager().registerEvents(this,plugin);
        try {
            var first=tester.openInventory(top);
            require(first!=null && first==views[0] && opens==1,"first open");
            var second=audience.openInventory(top);
            require(second!=null && second==views[1] && opens==2,"second open");
            both();
            witness("ready");
        } catch (RuntimeException | Error error) {
            HandlerList.unregisterAll(this);
            throw error;
        }
    }
    // Bukkit isolates listener exceptions. Keep a failed stale packet from being hidden by later valid events.
    private void inspect(InventoryEvent event,Runnable check) {
        if (event.getInventory()!=top) return;
        try {
            var view=event.getView();
            require(Bukkit.isPrimaryThread() && !event.isAsynchronous() && view.getTopInventory()==top &&
                    view.getTitle().equals(TITLE) && top.getSize()==18 && top.getType()==InventoryType.CHEST &&
                    top.getHolder()==null,"wrong shared inventory or event thread");
            check.run();
        } catch (RuntimeException | Error error) {
            if (failure==null) failure=error;
            throw error;
        }
    }
    @EventHandler(priority=EventPriority.MONITOR) public void opened(InventoryOpenEvent event) {
        inspect(event,()->{
            require(opens<2 && clicks==0 && closes==0 && !event.isCancelled() &&
                    event.getPlayer()==(opens==0 ? tester : audience),"unexpected open event "+opens);
            item(event.getView().getCursor(),Material.AIR);
            views[opens++]=event.getView();
        });
    }
    @EventHandler(priority=EventPriority.MONITOR) public void click(InventoryClickEvent event) {
        inspect(event,()->{
            require(opens==2 && clicks<SLOTS.length && closes==0 && !event.isCancelled(),"unexpected click "+clicks);
            int index=clicks%2,slot=SLOTS[clicks];
            var player=index==0 ? tester : audience;
            var material=index==0 ? Material.COPPER_INGOT : Material.IRON_INGOT;
            boolean pickup=clicks<2;
            require(event.getWhoClicked()==player && event.getView()==views[index] &&
                    event.getRawSlot()==slot && event.getSlot()==slot && event.getClickedInventory()==top &&
                    event.getSlotType()==InventoryType.SlotType.CONTAINER && event.getClick()==ClickType.LEFT &&
                    event.getAction()==(pickup ? InventoryAction.PICKUP_ALL : InventoryAction.PLACE_ALL),
                    "wrong player, slot or action at click "+clicks);
            both();
            item(event.getCursor(),pickup ? Material.AIR : material);
            item(event.getCurrentItem(),pickup ? material : null);
            clicks++;
            witness(player.getName()+" "+slot);
        });
    }
    @EventHandler(priority=EventPriority.MONITOR) public void drag(InventoryDragEvent event) {
        inspect(event,()->{ throw new AssertionError("Obsolete shared drag reached Bukkit"); });
    }
    @EventHandler(priority=EventPriority.MONITOR) public void close(InventoryCloseEvent event) {
        inspect(event,()->{
            var player=closes==0 ? tester : audience;
            require(opens==2 && clicks==SLOTS.length && closes<2 && finishing==(closes==1) &&
                    event.getPlayer()==player && event.getView()==views[closes],"unexpected close "+closes);
            cursor(player,views[closes],Material.AIR);
            if (closes==0) cursor(audience,views[1],Material.AIR);
            contents();
            closes++;
            witness("close "+player.getName());
        });
    }
    void finish() {
        try {
            require(Bukkit.isPrimaryThread() && clicks==SLOTS.length && closes==1 && !finishing &&
                    top.getViewers().equals(java.util.List.of(audience)),"expected only the audience after the client close");
            cursor(audience,views[1],Material.AIR);
            contents();
            finishing=true;
            audience.closeInventory();
            require(closes==2 && top.getViewers().isEmpty(),"last close or viewer cleanup");
            contents();
        } finally { HandlerList.unregisterAll(this); }
        witness("done");
    }
}

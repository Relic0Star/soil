package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** Forge closes the first window during Open and the second inside a native pickup. */
final class ReentrantMenu implements Listener {
    private static final String TITLE="Soil Reentry";
    private final Welcome plugin;
    private final Player tester;
    private Inventory top;
    private InventoryView view;
    private int opens,clicks,closes;
    private boolean failed;
    private BroadcastMenu broadcast;

    ReentrantMenu(Welcome plugin,Player tester) {
        this.plugin=plugin;
        this.tester=tester;
    }
    private void witness(String message) { plugin.getLogger().info("WITNESS reentry "+message); }
    private void require(boolean valid,String message) {
        if (failed || !valid) {
            failed=true;
            throw new AssertionError("Reentry "+message);
        }
    }
    private void marker(ItemStack stack) {
        require(stack!=null && stack.getType()==Material.ECHO_SHARD && stack.getAmount()==5,"wrong marker");
    }
    private void transferred() {
        require(top.isEmpty(),"top retained a copy");
        var items=tester.getInventory().getContents();
        require(items.length>13,"missing player inventory");
        for (int i=0;i<items.length;i++) {
            if (i==13) marker(items[i]);
            else require(items[i]==null || items[i].getType()==Material.AIR,"unexpected player slot "+i);
        }
    }
    void command(String arg) {
        require(Bukkit.isPrimaryThread() && tester.getName().equals("SoilTester") &&
                tester.getGameMode()==GameMode.SURVIVAL && Bukkit.getPlayer(tester.getUniqueId())==tester,"session");
        // Welcome creates a fresh command handler after reentrydone. The second
        // scenario starts with the two player stacks installed by the protocol test.
        if (broadcast==null && top==null && arg.equals("reentryopen") && !tester.getInventory().isEmpty())
            broadcast=new BroadcastMenu();
        if (broadcast!=null) {
            broadcast.command(arg);
            return;
        }
        switch (arg) {
            case "reentryopen" -> {
                require(top==null && tester.getInventory().isEmpty(),"initial inventory");
                top=Bukkit.createInventory(null,45,TITLE);
                top.setItem(44,new ItemStack(Material.ECHO_SHARD,5));
                Bukkit.getPluginManager().registerEvents(this,plugin);
                var result=tester.openInventory(top);
                require(result==null && opens==1 && view!=null && clicks==0 && closes==0 &&
                        top.getViewers().isEmpty(),"aborted open published a view or close");
                view=null;
                transferred();
                witness("aborted");
            }
            case "reentryagain" -> {
                require(opens==1 && view==null && closes==0 && top.getViewers().isEmpty(),"before reopen");
                transferred();
                var result=tester.openInventory(top);
                require(opens==2 && result!=null && result==view && tester.getOpenInventory()==view &&
                        top.getViewers().equals(java.util.List.of(tester)),"reopened view");
                transferred();
                witness("reopened");
            }
            case "reentrydone" -> {
                try {
                    require(opens==2 && closes==1 && clicks==1 && view==null && top.getViewers().isEmpty(),
                            "unexpected event counts or retained viewer");
                    transferred();
                    tester.getInventory().clear(13);
                    require(tester.getInventory().isEmpty(),"cleanup");
                } finally { HandlerList.unregisterAll(this); }
                witness("done");
            }
            default -> throw new IllegalArgumentException(arg);
        }
    }
    private void check(InventoryEvent event) {
        var current=event.getView();
        require(Bukkit.isPrimaryThread() && !event.isAsynchronous() && current.getPlayer()==tester &&
                current.getTopInventory()==top && current.getBottomInventory()==tester.getInventory() &&
                current.getTitle().equals(TITLE) && top.getSize()==45 && current.getCursor().getType()==Material.AIR,
                "view or cursor");
    }
    @EventHandler(priority=EventPriority.MONITOR) public void open(InventoryOpenEvent event) {
        if (event.getInventory()!=top) return;
        check(event);
        require(view==null && opens<2 && clicks==0 && closes==0 && !event.isCancelled(),"unexpected open");
        if (opens==0) marker(top.getItem(44));
        else transferred();
        view=event.getView();
        witness("open "+(++opens));
    }
    @EventHandler(priority=EventPriority.MONITOR) public void pickup(InventoryClickEvent event) {
        if (event.getInventory()!=top) return;
        check(event);
        require(opens==2 && clicks==0 && closes==0 && !event.isCancelled() && event.getView()==view &&
                event.getClickedInventory()==tester.getInventory() && event.getRawSlot()==49 && event.getSlot()==13 &&
                event.getClick()==ClickType.LEFT && event.getAction()==InventoryAction.PICKUP_ALL,"unexpected click");
        marker(event.getCurrentItem());
        transferred();
        clicks++;
        witness("pickup 49");
    }
    @EventHandler(priority=EventPriority.MONITOR) public void close(InventoryCloseEvent event) {
        if (event.getInventory()!=top) return;
        // Count even a failed callback. The event dispatcher isolates listener exceptions.
        require(++closes==1 && opens==2 && clicks==1 && event.getView()==view,"phantom or duplicate close");
        check(event);
        transferred();
        view=null;
        witness("close 1");
    }

    private final class BroadcastMenu implements Listener {
        private static final String NAME="Soil Broadcast";
        private final Inventory inventory=Bukkit.createInventory(null,36,NAME);
        private InventoryView current;
        private int opened,clicked,closed;
        private boolean merged;

        private void log(String stage) { plugin.getLogger().info("WITNESS broadcast "+stage); }
        private boolean item(ItemStack stack,Material material,int count) {
            return stack!=null && stack.getType()==material && stack.getAmount()==count;
        }
        private void seed() {
            require(inventory.isEmpty(),"broadcast top was not empty");
            var items=tester.getInventory().getContents();
            require(items.length>10,"broadcast player storage");
            for (int i=0;i<items.length;i++) {
                var stack=items[i];
                require(i==9 ? item(stack,Material.STONE,7) : i==10 ? item(stack,Material.DIAMOND,1) :
                        stack==null || stack.getType()==Material.AIR,"broadcast seed slot "+i);
            }
        }
        private boolean contents(boolean afterMerge) {
            if (!tester.getInventory().isEmpty()) return false;
            for (int i=0;i<inventory.getSize();i++) {
                var stack=inventory.getItem(i);
                boolean valid=switch (i) {
                    case 0 -> item(stack,Material.STONE,afterMerge ? 64 : 7);
                    case 1 -> item(stack,Material.DIAMOND,1);
                    case 2 -> afterMerge ? item(stack,Material.STONE,3) : stack==null;
                    default -> stack==null;
                };
                if (!valid) return false;
            }
            return true;
        }
        private void checkView(InventoryEvent event) {
            var seen=event.getView();
            require(Bukkit.isPrimaryThread() && !event.isAsynchronous() && seen.getPlayer()==tester &&
                    seen.getTopInventory()==inventory && seen.getBottomInventory()==tester.getInventory() &&
                    seen.getTitle().equals(NAME) && seen.getCursor().getType()==Material.AIR,"broadcast view");
        }
        void command(String arg) {
            switch (arg) {
                case "reentryopen" -> {
                    require(current==null && opened==closed && opened<2 && inventory.getViewers().isEmpty(),
                            "broadcast open order");
                    if (opened==0) {
                        seed();
                        Bukkit.getPluginManager().registerEvents(this,plugin);
                    } else require(merged && contents(true),"broadcast detached contents");
                    var result=tester.openInventory(inventory);
                    require(result!=null && result==current && tester.getOpenInventory()==current &&
                            current.getCursor().getType()==Material.AIR && inventory.getViewers().equals(java.util.List.of(tester)),
                            "broadcast active view");
                    if (opened==1) seed();
                    else require(contents(true),"broadcast reopened contents");
                    log("ready "+opened);
                }
                case "reentryagain" -> {
                    require(opened==1 && clicked==1 && closed==0 && !merged && current!=null &&
                            tester.getOpenInventory()==current && current.getCursor().getType()==Material.AIR,
                            "broadcast merge order");
                    boolean visible=contents(false);
                    // Seven existing stones leave room for 57. The remaining
                    // three must skip the diamond placed by the slot listener.
                    var excess=inventory.addItem(new ItemStack(Material.STONE,60));
                    require(excess.isEmpty() && contents(true),"broadcast merge overwrote the diamond");
                    require(visible && current.getCursor().getType()==Material.AIR,"broadcast pre-merge mirror or cursor");
                    merged=true;
                    log("merged");
                }
                case "reentrydone" -> {
                    try {
                        require(opened==2 && clicked==1 && closed==2 && current==null && merged &&
                                inventory.getViewers().isEmpty() && contents(true),"broadcast final inventory");
                        inventory.clear();
                        require(inventory.isEmpty() && tester.getInventory().isEmpty(),"broadcast cleanup");
                    } finally { HandlerList.unregisterAll(this); }
                    log("done");
                }
                default -> throw new IllegalArgumentException(arg);
            }
        }
        @EventHandler(priority=EventPriority.MONITOR) public void open(InventoryOpenEvent event) {
            if (event.getInventory()!=inventory) return;
            checkView(event);
            require(!event.isCancelled() && current==null && opened==closed && opened<2 &&
                    clicked==opened && (opened==0 || merged && contents(true)),"broadcast open event");
            current=event.getView();
            log("open "+(++opened));
        }
        @EventHandler(priority=EventPriority.MONITOR) public void shift(InventoryClickEvent event) {
            if (event.getInventory()!=inventory) return;
            checkView(event);
            require(opened==1 && clicked==0 && closed==0 && event.getView()==current && !event.isCancelled() &&
                    event.getClickedInventory()==tester.getInventory() && event.getRawSlot()==36 && event.getSlot()==9 &&
                    event.getClick()==ClickType.SHIFT_LEFT && event.getAction()==InventoryAction.MOVE_TO_OTHER_INVENTORY &&
                    item(event.getCurrentItem(),Material.STONE,7),"broadcast shift event");
            seed();
            clicked++;
            log("shift 36");
        }
        @EventHandler(priority=EventPriority.MONITOR) public void close(InventoryCloseEvent event) {
            if (event.getInventory()!=inventory) return;
            checkView(event);
            require(opened==closed+1 && event.getView()==current && clicked==1 && merged && contents(true),
                    "broadcast close event");
            current=null;
            log("close "+(++closed));
        }
    }
}

package check.welcome;

import java.util.List;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** Real block windows, driven by the protocol client in native-chest-proof.mjs. */
public final class NativeChestProbe implements Listener {
    private record Shortcut(ClickType click,InventoryAction action,int hotbar) {}
    private static final List<Shortcut> SHORTCUTS=List.of(
            new Shortcut(ClickType.NUMBER_KEY,InventoryAction.HOTBAR_SWAP,8),
            new Shortcut(ClickType.DROP,InventoryAction.DROP_ONE_SLOT,-1),
            new Shortcut(ClickType.CONTROL_DROP,InventoryAction.DROP_ALL_SLOT,-1),
            new Shortcut(ClickType.MIDDLE,InventoryAction.CLONE_STACK,-1));
    private enum Contents { INITIAL, CARRIED, SETTLED }
    private static NativeChestProbe active;
    private final Welcome plugin;
    private final Player player;
    private final String kind,title;
    private final InventoryType type;
    private final int size,slot,expectedOpens;
    private final boolean spread,offhand;
    private int opens,clicks,drags,closes,shortcuts;
    private boolean failed;
    private InventoryView closed;

    private NativeChestProbe(Welcome plugin,Player player,String kind) {
        this.plugin=plugin;
        this.player=player;
        this.kind=kind;
        title=switch (kind) {
            case "chest" -> "Soil Chest";
            case "trapped" -> "Soil Trap";
            case "barrel" -> "Soil Barrel";
            case "hopper" -> "Soil Hopper";
            case "dispenser" -> "Soil Dispenser";
            case "dropper" -> "Soil Dropper";
            case "drag" -> "Soil Drag";
            case "offhand" -> "Soil Offhand";
            default -> throw new IllegalArgumentException(kind);
        };
        spread=kind.equals("drag");
        offhand=kind.equals("offhand");
        expectedOpens=spread || offhand ? 1 : 2;
        type=switch (kind) {
            case "barrel" -> InventoryType.BARREL;
            case "hopper" -> InventoryType.HOPPER;
            case "dispenser" -> InventoryType.DISPENSER;
            case "dropper" -> InventoryType.DROPPER;
            default -> InventoryType.CHEST;
        };
        size=switch (kind) {
            case "trapped" -> 54;
            case "hopper" -> 5;
            case "dispenser","dropper" -> 9;
            default -> 27;
        };
        slot=size==54 ? 27 : 0;
    }

    public static void command(Welcome plugin,Player player,String[] args) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !Bukkit.isPrimaryThread() ||
                !player.getName().equals("SoilTester") || Bukkit.getPlayer(player.getUniqueId())!=player ||
                args.length<2 || !args[0].equals("nativechest"))
            throw new AssertionError("Unexpected native chest command or session");
        if (args.length==2 && args[1].startsWith("control")) {
            if (active!=null) throw new AssertionError("Native chest probe still active at control");
            assertUnregistered(plugin);
            if (args[1].equals("controlcleanup")) {
                player.closeInventory();
                plugin.getLogger().info("CLEANUP nativechest control stopped and closed");
                return;
            }
            if (!args[1].equals("controlbefore") && !args[1].equals("controlafter"))
                throw new IllegalArgumentException(args[1]);
            // Do not register a witness for this click. A listener would change the very
            // branch under test. The ordinary close observers are independent of both lists.
            int clicks=InventoryClickEvent.getHandlerList().getRegisteredListeners().length;
            int drags=InventoryDragEvent.getHandlerList().getRegisteredListeners().length;
            if (clicks!=0 || drags!=0) throw new AssertionError("Native control listeners "+clicks+"/"+drags);
            plugin.getLogger().info("CONTROL nativechest "+args[1].substring(7)+" click="+clicks+" drag="+drags);
            return;
        }
        if (args.length==3 && args[1].equals("setup")) {
            if (active!=null) throw new AssertionError("Native chest probe already active");
            var probe=new NativeChestProbe(plugin,player,args[2]);
            probe.inventory(false);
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
        boolean cleanup=args.length==2 && args[1].equals("cleanup");
        var probe=active;
        if (cleanup && probe==null) {
            assertUnregistered(plugin);
            plugin.getLogger().info("CLEANUP nativechest inactive");
            return;
        }
        if (probe==null || probe.plugin!=plugin || probe.player!=player || args.length!=2)
            throw new AssertionError("Missing native chest probe session");
        if (cleanup) {
            probe.stop();
            player.closeInventory();
            // A failed run must wait for both operations before touching the native slots.
            plugin.getLogger().info("CLEANUP nativechest "+probe.kind+" stopped and closed");
            return;
        }
        if (!args[1].equals("verify")) throw new IllegalArgumentException(args[1]);
        try {
            probe.require(probe.actionsComplete() && probe.closes==1 && probe.closed!=null,
                    "incomplete or duplicate events");
            probe.inventory(true);
            try {
                probe.closed.getTopInventory();
                throw new AssertionError("Native chest view survived its close callback");
            } catch (IllegalStateException retired) { /* The close snapshot is callback-scoped. */ }
        } catch (RuntimeException | Error failure) {
            try { probe.stop(); }
            catch (RuntimeException | Error cleanupFailure) { failure.addSuppressed(cleanupFailure); }
            throw failure;
        }
        probe.stop();
        probe.witness("verified");
    }

    private static void assertUnregistered(Welcome plugin) {
        if (HandlerList.getRegisteredListeners(plugin).stream().anyMatch(entry->entry.getListener() instanceof NativeChestProbe))
            throw new AssertionError("Native chest listener still registered after cleanup");
    }
    private void stop() {
        HandlerList.unregisterAll(this);
        assertUnregistered(plugin);
        if (active==this) active=null;
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        if (event.getPlayer()==player) stop();
    }
    @EventHandler public void disable(PluginDisableEvent event) {
        if (event.getPlugin()==plugin) stop();
    }

    private void witness(String step) { plugin.getLogger().info("WITNESS nativechest "+kind+" "+step); }
    private void require(boolean ok,String message) {
        if (failed || !ok) {
            failed=true;
            throw new AssertionError("Native "+kind+" "+message+" at "+opens+"/"+clicks+"/"+drags+"/"+closes);
        }
    }
    private boolean actionsComplete() {
        return opens==expectedOpens && clicks==2 && drags==(spread ? 2 : 0) &&
                shortcuts==(kind.equals("chest") ? SHORTCUTS.size() : 0);
    }
    private void item(ItemStack stack,int diamonds,String where) {
        require(diamonds>0 ? stack!=null && stack.getType()==Material.DIAMOND && stack.getAmount()==diamonds :
                stack==null || stack.getType()==Material.AIR,where);
    }
    private void tagged(ItemStack stack,boolean diamond,String where) {
        require(stack!=null && stack.getType()==(diamond ? Material.DIAMOND : Material.EMERALD) &&
                stack.getAmount()==(diamond ? 3 : 2),where);
        var meta=stack.getItemMeta();
        require(meta!=null && meta.hasCustomModelData() && meta.getCustomModelData()==(diamond ? 761 : 762) &&
                meta.getAsString().contains(diamond ? "soil_native_f:71s" : "soil_native_f:72s"),where+" tags");
    }
    private void inventory(boolean moved) {
        require(player.getGameMode()==GameMode.CREATIVE,"unexpected game mode");
        var contents=player.getInventory().getContents();
        if (offhand) {
            require(contents.length==41,"missing offhand");
            for (int i=0;i<40;i++) item(contents[i],0,"player slot "+i);
            tagged(contents[40],moved,"slot 40");
            tagged(player.getInventory().getItemInOffHand(),moved,"offhand");
            return;
        }
        int target=spread ? 9 : 8;
        require(contents.length>target,"missing player slot");
        for (int i=0;i<contents.length;i++) item(contents[i],moved && i==target ? 3 : 0,"player slot "+i);
    }
    private void check(InventoryEvent event,Contents contents) {
        require(Bukkit.isPrimaryThread() && !event.isAsynchronous() && active==this &&
                Bukkit.getPlayer(player.getUniqueId())==player,"stale or asynchronous callback");
        var view=event.getView();
        var top=event.getInventory();
        require(view.getPlayer()==player && player.getOpenInventory()==view && view.getTopInventory()==top &&
                view.getBottomInventory()==player.getInventory() && view.getType()==type && top.getType()==type &&
                top.getSize()==size && title.equals(view.getTitle()),"view, type, size or title");
        var at=top.getLocation();
        require(at!=null && at.getWorld()==player.getWorld() && at.getX()==(size==54 ? 8.5 : 8) &&
                at.getY()==70 && at.getZ()==12,"location");
        int amount=switch (contents) {
            case INITIAL -> spread ? 6 : 3;
            case CARRIED -> 0;
            case SETTLED -> spread ? 3 : 0;
        };
        int target=contents==Contents.SETTLED ? 1 : slot;
        item(view.getCursor(),contents==Contents.CARRIED ? 6 : 0,"cursor");
        for (int i=0;i<size;i++) {
            if (offhand && i==0) tagged(top.getItem(i),contents==Contents.INITIAL,"container slot 0");
            else item(top.getItem(i),i==target ? amount : 0,"container slot "+i);
        }
        if (spread) item(view.getItem(27),contents==Contents.SETTLED ? 3 : 0,"first player storage slot");
        inventory(contents==Contents.SETTLED);
    }

    @EventHandler public void open(InventoryOpenEvent event) {
        if (event.getPlayer()!=player) return;
        require(++opens<=expectedOpens && clicks==0 && closes==0 && !event.isCancelled(),"unexpected open");
        check(event,Contents.INITIAL);
        if (expectedOpens==2 && opens==1) event.setCancelled(true);
        witness(event.isCancelled() ? "open denied" : "open allowed");
    }
    @EventHandler public void click(InventoryClickEvent event) {
        if (event.getWhoClicked()!=player) return;
        boolean shortcut=kind.equals("chest") && shortcuts<SHORTCUTS.size();
        if (!shortcut) clicks++;
        require(clicks<=2 && opens==expectedOpens && drags==0 && closes==0 && !event.isCancelled(),
                "unexpected click");
        boolean single=spread && clicks==2;
        check(event,single ? Contents.CARRIED : Contents.INITIAL);
        int raw=single ? 1 : slot;
        require(event.getClickedInventory()==event.getInventory() && event.getRawSlot()==raw &&
                event.getSlot()==raw && event.getSlotType()==InventoryType.SlotType.CONTAINER,"click target");
        if (shortcut) {
            var key=SHORTCUTS.get(shortcuts++);
            require(clicks==0 && event.getClick()==key.click() && event.getAction()==key.action() &&
                    event.getHotbarButton()==key.hotbar(),"shortcut "+key.click());
            item(event.getCurrentItem(),3,"shortcut stack");
            item(event.getCursor(),0,"shortcut cursor");
            event.setCancelled(true);
            witness(key.click().name()+" denied");
            return;
        }
        if (offhand) {
            // Both sides are occupied. The stale retry must never reach this listener.
            require(event.getClick()==ClickType.SWAP_OFFHAND && event.getHotbarButton()==-1 &&
                    event.getAction()==InventoryAction.HOTBAR_MOVE_AND_READD,"offhand action");
            tagged(event.getCurrentItem(),true,"clicked stack");
            item(event.getCursor(),0,"click cursor");
            if (clicks==1) event.setCancelled(true);
            witness(event.isCancelled() ? "swap denied" : "swap allowed");
            return;
        }
        if (spread) {
            // A one-slot left drag is a normal PLACE_ALL click, never a drag event.
            require(event.getClick()==ClickType.LEFT &&
                    event.getAction()==(single ? InventoryAction.PLACE_ALL : InventoryAction.PICKUP_ALL),
                    "pickup or single-slot drag action");
            item(event.getCurrentItem(),single ? 0 : 6,"clicked stack");
            item(event.getCursor(),single ? 6 : 0,"click cursor");
            if (single) event.setCancelled(true);
            witness(single ? "single denied" : "pickup");
            return;
        }
        require(event.getClick()==ClickType.SHIFT_LEFT && event.getAction()==InventoryAction.MOVE_TO_OTHER_INVENTORY,
                "shift-click action");
        item(event.getCurrentItem(),3,"clicked stack");
        item(event.getCursor(),0,"click cursor");
        if (clicks==1) event.setCancelled(true);
        witness(event.isCancelled() ? "click denied" : "click allowed");
    }
    @EventHandler public void drag(InventoryDragEvent event) {
        if (event.getWhoClicked()!=player) return;
        require(++drags<=2 && spread && opens==1 && clicks==2 && closes==0 && !event.isCancelled(),
                "unexpected drag");
        // Both attempts must still see all six diamonds on the cursor.
        check(event,Contents.CARRIED);
        var raw=Set.of(1,27);
        require(event.getType()==DragType.EVEN && event.getRawSlots().equals(raw) &&
                event.getView().convertSlot(1)==1 && event.getView().convertSlot(27)==9 &&
                event.getInventorySlots().equals(Set.of(1,9)) && event.getNewItems().keySet().equals(raw),
                "drag type or slots");
        item(event.getOldCursor(),6,"old drag cursor");
        item(event.getCursor(),0,"proposed drag cursor");
        for (int index:raw) {
            item(event.getView().getItem(index),0,"occupied drag slot "+index);
            item(event.getNewItems().get(index),3,"proposed drag slot "+index);
        }
        if (drags==1) event.setCancelled(true);
        witness(event.isCancelled() ? "drag denied" : "drag allowed");
    }
    @EventHandler public void close(InventoryCloseEvent event) {
        if (event.getPlayer()!=player) return;
        require(++closes==1 && actionsComplete(),"unexpected close");
        check(event,Contents.SETTLED);
        player.closeInventory();
        // Listener exceptions are isolated. A nested close must still fail the outer check.
        require(closes==1,"recursive close");
        closed=event.getView();
        witness("close");
    }
}

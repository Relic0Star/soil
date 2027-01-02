package dev.soil.runtime;

import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import java.util.*;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;

/** Fixed-size, owner-thread totals for bridge-originated dispatches only.
 * No event, plugin, player, native object or arbitrary key is retained. */
@SuppressWarnings("deprecation")
final class BridgeEvents {
    private static final class Row {
        final HandlerList handlers;
        long dispatched,cancelled,failed,lastTick=-1;
        String lastResult="none";
        Row(HandlerList handlers) { this.handlers=handlers; }
        void record(Event event,boolean success,int tick) {
            dispatched++;
            lastTick=Integer.toUnsignedLong(tick);
            if (!success) { failed++;lastResult="failed"; }
            else if (event instanceof Cancellable c && c.isCancelled()) { cancelled++;lastResult="cancelled"; }
            else lastResult="returned";
        }
        String line(String event,boolean json) {
            int registered=handlers.getRegisteredListeners().length;
            // Both strings are from the fixed tables below, never plugin input.
            if (json) return "{\"schema\":1,\"scope\":\"bridge\",\"event\":\""+event+"\",\"registered\":"+registered+
                    ",\"dispatched\":"+dispatched+",\"cancelled\":"+cancelled+",\"failed\":"+failed+
                    ",\"lastTick\":"+lastTick+",\"lastResult\":\""+lastResult+"\"}";
            return "event="+event+" registered="+registered+" dispatched="+dispatched+" cancelled="+cancelled+
                    " failed="+failed+" lastTick="+lastTick+" lastResult="+lastResult;
        }
    }
    private final Map<Class<? extends Event>,Row> rows=new LinkedHashMap<>();
    BridgeEvents() {
        rows.put(PlayerInteractEvent.class,new Row(PlayerInteractEvent.getHandlerList()));
        rows.put(BlockBreakEvent.class,new Row(BlockBreakEvent.getHandlerList()));
        rows.put(BlockPlaceEvent.class,new Row(BlockPlaceEvent.getHandlerList()));
        rows.put(BlockMultiPlaceEvent.class,new Row(BlockMultiPlaceEvent.getHandlerList()));
        rows.put(InventoryOpenEvent.class,new Row(InventoryOpenEvent.getHandlerList()));
        rows.put(InventoryCloseEvent.class,new Row(InventoryCloseEvent.getHandlerList()));
        rows.put(InventoryClickEvent.class,new Row(InventoryClickEvent.getHandlerList()));
        rows.put(InventoryDragEvent.class,new Row(InventoryDragEvent.getHandlerList()));
        rows.put(PlayerPickupItemEvent.class,new Row(PlayerPickupItemEvent.getHandlerList()));
        rows.put(EntityPickupItemEvent.class,new Row(EntityPickupItemEvent.getHandlerList()));
        rows.put(PlayerDropItemEvent.class,new Row(PlayerDropItemEvent.getHandlerList()));
        rows.put(PlayerSwapHandItemsEvent.class,new Row(PlayerSwapHandItemsEvent.getHandlerList()));
        rows.put(PlayerItemHeldEvent.class,new Row(PlayerItemHeldEvent.getHandlerList()));
        rows.put(PlayerCommandSendEvent.class,new Row(PlayerCommandSendEvent.getHandlerList()));
        rows.put(InventoryMoveItemEvent.class,new Row(InventoryMoveItemEvent.getHandlerList()));
        rows.put(InventoryPickupItemEvent.class,new Row(InventoryPickupItemEvent.getHandlerList()));
        rows.put(PlayerBucketFillEvent.class,new Row(PlayerBucketFillEvent.getHandlerList()));
        rows.put(PlayerBucketEmptyEvent.class,new Row(PlayerBucketEmptyEvent.getHandlerList()));
        rows.put(PlayerInteractEntityEvent.class,new Row(PlayerInteractEntityEvent.getHandlerList()));
        rows.put(PlayerInteractAtEntityEvent.class,new Row(PlayerInteractAtEntityEvent.getHandlerList()));
        rows.put(PlayerArmorStandManipulateEvent.class,new Row(PlayerArmorStandManipulateEvent.getHandlerList()));
        rows.put(PlayerItemFrameChangeEvent.class,new Row(PlayerItemFrameChangeEvent.getHandlerList()));
    }
    void completed(Event event,boolean success,int tick) {
        var row=rows.get(event.getClass());
        if (row!=null) row.record(event,success,tick);
    }
    List<String> lines(boolean json) {
        var result=new ArrayList<String>(rows.size());
        rows.forEach((type,row)->result.add(row.line(type.getSimpleName(),json)));
        return List.copyOf(result);
    }
}

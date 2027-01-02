package check.welcome;

import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** The protocol driver locks each hopper and checks both native inventories between steps. */
public final class HopperMoveProbe implements Listener {
    private static final List<String> STEPS=List.of("push deny","push edit","push meta","push allow",
            "pull deny","pull edit","pull meta","pull allow");
    private static final List<String> DOUBLE_STEPS=List.of("pushdouble deny","pushdouble allow",
            "pulldouble deny","pulldouble allow");
    private static HopperMoveProbe active;
    private final Welcome plugin;
    private final Player player;
    private final boolean joined;
    private final List<String> steps;
    private int step=-1,calls;
    private long lastTick;
    private boolean failed,staleChecked;
    private InventoryMoveItemEvent previous;

    private HopperMoveProbe(Welcome plugin,Player player,boolean joined) {
        this.plugin=plugin;
        this.player=player;
        this.joined=joined;
        steps=joined ? DOUBLE_STEPS : STEPS;
    }

    public static void command(Welcome plugin,Player player,String[] args) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !Bukkit.isPrimaryThread() ||
                !player.getName().equals("SoilTester") || Bukkit.getPlayer(player.getUniqueId())!=player ||
                args.length<2 || !args[0].equals("hoppermove")) throw new AssertionError("Unexpected hopper command");
        var probe=active;
        if (probe!=null && (probe.plugin!=plugin || probe.player!=player)) throw new AssertionError("Stale hopper session");
        if (args.length==2 && (args[1].equals("cleanup") || args[1].equals("abort"))) {
            if (probe!=null) probe.stop();
            else assertUnregistered(plugin);
            plugin.getLogger().info("WITNESS hoppermove "+(args[1].equals("abort") ? "aborted" : "cleanup"));
            return;
        }
        if (args.length==2 && (args[1].equals("setup") || args[1].equals("double"))) {
            if (probe!=null) throw new AssertionError("Duplicate hopper setup");
            probe=new HopperMoveProbe(plugin,player,args[1].equals("double"));
            active=probe;
            try { Bukkit.getPluginManager().registerEvents(probe,plugin); }
            catch (RuntimeException | Error failure) {
                try { probe.stop(); }
                catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
            probe.witness(probe.joined ? "double ready" : "ready");
            return;
        }
        if (probe==null) throw new AssertionError("Missing hopper setup");
        if (args.length==2 && args[1].equals("stalecheck")) {
            probe.require(probe.joined && probe.step==0 && probe.steps.get(probe.step).equals("pushdouble deny") &&
                    !probe.staleChecked && probe.calls==0 && probe.previous==null,"stale handler dispatched a move");
            var world=player.getWorld();
            probe.require(world.getBlockAt(13,75,12).getType()==Material.REDSTONE_BLOCK &&
                    world.getBlockAt(13,73,12).getType()==Material.REDSTONE_BLOCK,"stale fixture is unlocked");
            probe.staleChecked=true;
            probe.witness("stale pair quiet");
            return;
        }
        probe.require(probe.step<0 || probe.calls>0,"missing callback");
        probe.expired();
        if (args.length==2 && args[1].equals("verify")) {
            probe.require(probe.step==probe.steps.size()-1,"incomplete sequence");
            probe.stop();
            probe.witness(probe.joined ? "double verified" : "verified");
            return;
        }
        probe.require(args.length==3 && probe.step+1<probe.steps.size() &&
                probe.steps.get(probe.step+1).equals(args[1]+" "+args[2]),"unexpected step");
        probe.calls=0;
        probe.witness("armed "+probe.steps.get(++probe.step));
    }

    private void witness(String message) { plugin.getLogger().info("WITNESS hoppermove "+message); }
    private void require(boolean ok,String message) {
        if (failed || !ok) throw new AssertionError("Hopper "+message+" at "+step+"/"+calls);
    }
    private static void assertUnregistered(Welcome plugin) {
        if (HandlerList.getRegisteredListeners(plugin).stream().anyMatch(entry->entry.getListener() instanceof HopperMoveProbe))
            throw new AssertionError("Hopper move listener still registered after cleanup");
    }
    private void stop() {
        HandlerList.unregisterAll(this);
        assertUnregistered(plugin);
        if (active==this) active=null;
    }
    @EventHandler public void quit(PlayerQuitEvent event) { if (event.getPlayer()==player) stop(); }
    @EventHandler public void disable(PluginDisableEvent event) { if (event.getPlugin()==plugin) stop(); }

    private void expired() {
        if (previous==null) return;
        for (var inv:List.of(previous.getSource(),previous.getDestination())) {
            try {
                inv.getItem(0);
                throw new AssertionError("Hopper inventory survived callback");
            } catch (IllegalStateException expected) { /* callback-scoped */ }
        }
        previous=null;
    }
    private boolean diamond(ItemStack item) {
        return item!=null && item.getType()==Material.DIAMOND && item.getAmount()==1;
    }
    private void inventory(Inventory inv,InventoryType type,double x,int y,boolean source) {
        var at=inv.getLocation();
        int size=type==InventoryType.HOPPER ? 5 : joined ? 54 : 27;
        require(inv.getType()==type && inv.getSize()==size && at!=null && at.getWorld()==player.getWorld() &&
                at.getX()==x && at.getY()==y && at.getZ()==12,"inventory type, size or position");
        for (int i=0;i<size;i++) {
            var item=inv.getItem(i);
            // Facing north, the connected western half starts at raw slot 27.
            Material expected=source && i==0 ? Material.DIAMOND :
                    joined && i==27 ? Material.EMERALD :
                    joined && !source && size==5 && i>0 ? Material.COBBLESTONE : Material.AIR;
            require(expected==Material.AIR ? item==null || item.getType()==Material.AIR :
                    item!=null && item.getType()==expected && item.getAmount()==1 && !item.hasItemMeta(),"slot "+i);
        }
        try {
            inv.setItem(0,new ItemStack(Material.EMERALD));
            throw new AssertionError("Writable hopper inventory");
        } catch (UnsupportedOperationException expected) { /* read-only */ }
    }

    private void nestedPull() {
        var handlers=InventoryMoveItemEvent.getHandlerList();
        handlers.unregister(this);
        try {
            require(handlers.getRegisteredListeners().length==0,"move listener still present");
            var reply=Soil.plugin(plugin).call("mod:soilcheck/hoppernested",
                    player.getUniqueId().toString().getBytes(StandardCharsets.UTF_8));
            require(Arrays.equals(reply,"blocked".getBytes(StandardCharsets.UTF_8)),"powered nested pull moved an item");
            witness("nested pull blocked");
        } catch (Exception failure) {
            throw new IllegalStateException("Forge nested hopper probe failed",failure);
        } finally {
            if (active==this && plugin.isEnabled())
                Bukkit.getPluginManager().registerEvent(InventoryMoveItemEvent.class,this,EventPriority.NORMAL,
                        (listener,event)->move((InventoryMoveItemEvent)event),plugin);
        }
    }

    @EventHandler public void move(InventoryMoveItemEvent event) {
        if (failed) { event.setCancelled(true);return; }
        try {
            require(Bukkit.isPrimaryThread() && !event.isAsynchronous(),"asynchronous callback");
            var at=event.getInitiator().getLocation();
            if (at==null || at.getWorld()!=player.getWorld() || at.getZ()!=12 ||
                    !(at.getY()==73 && (at.getX()==9 || at.getX()==12) || at.getY()==75 && at.getX()==12)) return;
            require(!event.isCancelled() && active==this && step>=0 &&
                    Bukkit.getPlayer(player.getUniqueId())==player,"unexpected callback");
            require(!joined || staleChecked,"callback before stale handler check");
            expired();
            long tick=at.getWorld().getGameTime();
            require(calls==0 || tick!=lastTick,"duplicate callback in one tick");
            lastTick=tick;
            String action=steps.get(step);
            boolean push=action.startsWith("push");
            var source=event.getSource();
            var destination=event.getDestination();
            require(event.getInitiator()==(push ? source : destination) && diamond(event.getItem()) &&
                    !event.getItem().hasItemMeta(),"initiator or offer");
            if (joined) {
                var world=player.getWorld();
                require(world.getBlockAt(13,push ? 75 : 73,12).getType()==Material.AIR &&
                        world.getBlockAt(13,push ? 73 : 75,12).getType()==Material.REDSTONE_BLOCK &&
                        world.getBlockAt(8,73,12).getType()==Material.REDSTONE_BLOCK,"unexpected power state");
                inventory(source,push ? InventoryType.HOPPER : InventoryType.CHEST,push ? 12 : 12.5,push ? 75 : 74,true);
                inventory(destination,push ? InventoryType.CHEST : InventoryType.HOPPER,push ? 12.5 : 12,push ? 74 : 73,false);
            } else {
                inventory(source,push ? InventoryType.HOPPER : InventoryType.CHEST,push ? 9 : 12,push ? 73 : 74,true);
                inventory(destination,push ? InventoryType.BARREL : InventoryType.HOPPER,push ? 9 : 12,push ? 72 : 73,false);
            }
            if (joined && step==0 && calls==0) nestedPull();
            source.getItem(0).setAmount(7);
            require(diamond(source.getItem(0)) && diamond(event.getItem()),"aliased source stack");
            if (action.endsWith("deny")) event.setCancelled(true);
            else if (action.endsWith("edit")) {
                if (push) event.setItem(new ItemStack(Material.EMERALD));
                else event.getItem().setAmount(2);
                require(!diamond(event.getItem()) && diamond(source.getItem(0)),"ineffective or aliased edit");
            } else if (action.endsWith("meta")) {
                var edit=event.getItem();
                var meta=edit.getItemMeta();
                meta.setCustomModelData(814);
                require(edit.setItemMeta(meta),"metadata rejected by the API");
                event.setItem(edit);
                require(diamond(event.getItem()) && event.getItem().getItemMeta().getCustomModelData()==814 &&
                        !source.getItem(0).hasItemMeta(),"metadata leaked into the source");
            } else require(calls==0,"duplicate allowed move");
            previous=event;
            if (++calls==1) witness("seen "+action);
        } catch (RuntimeException | Error failure) {
            // Bukkit isolates listener failures. Never let a later retry turn a failed step green.
            failed=true;
            event.setCancelled(true);
            throw failure;
        }
    }
}

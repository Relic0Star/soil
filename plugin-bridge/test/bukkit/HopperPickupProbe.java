package check.welcome;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** The driver checks the live block and ground NBT between these pre-write decisions. */
public final class HopperPickupProbe implements Listener {
    private static final long PREFIX=0x534f494c00000000L;
    private static final UUID WHOLE=new UUID(PREFIX,91);
    private static final UUID PARTIAL=new UUID(PREFIX,92);
    private static final UUID OWNER=new UUID(PREFIX,93);
    private static final UUID THROWER=new UUID(PREFIX,94);
    private static final UUID EXTRA=new UUID(PREFIX,95);
    private enum Phase { CONTROL, CHECKED, PAIR, SEALED, DENY, ALLOW, ABSORBED, PARTIAL, FINISHED }
    private static HopperPickupProbe active;
    private final Welcome plugin;
    private final Player player;
    private Phase phase=Phase.CONTROL;
    private InventoryPickupItemEvent previous;
    private UUID firstControl;
    private long controlTick;
    private int entityId;
    private boolean retired,failed;

    private HopperPickupProbe(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
    }
    private static void require(boolean ok,String detail) {
        if (!ok) throw new AssertionError("Hopper pickup "+detail);
    }
    private void witness(String step) { plugin.getLogger().info("WITNESS hopperpickup "+step); }

    public static void command(Welcome plugin,Player player,String[] args) {
        require(Boolean.getBoolean("soilcheck.clicks") && Bukkit.isPrimaryThread() &&
                player.getName().equals("SoilTester") && Bukkit.getPlayer(player.getUniqueId())==player &&
                args.length==2 && args[0].equals("hopperpickup"),"command or session");
        var probe=active;
        if (args[1].equals("setup")) {
            require(probe==null,"duplicate setup");
            probe=new HopperPickupProbe(plugin,player);
            Bukkit.getPluginManager().registerEvents(probe,plugin);
            active=probe;
            probe.witness("control ready");
            return;
        }
        if (args[1].equals("abort")) {
            if (probe!=null) {
                require(probe.plugin==plugin && probe.player==player,"stale abort");
                probe.stop();
            }
            plugin.getLogger().info("WITNESS hopperpickup aborted");
            return;
        }
        require(probe!=null && probe.plugin==plugin && probe.player==player,"stale command");
        switch (args[1]) {
            case "pair" -> {
                require(!probe.failed && probe.phase==Phase.CHECKED && probe.previous.isCancelled(),"missing control scan");
                expired(probe.previous);
                probe.previous=null;
                probe.phase=Phase.PAIR;
                probe.witness("pair ready");
            }
            case "retry" -> {
                require(!probe.failed && probe.phase==Phase.SEALED,"missing powered scan");
                expired(probe.previous);
                probe.previous=null;
                probe.phase=Phase.DENY;
                HandlerList.unregisterAll(probe);
                Bukkit.getPluginManager().registerEvents(probe,plugin);
                probe.witness("ready");
            }
            case "allow" -> {
                require(!probe.failed && probe.phase==Phase.DENY && probe.retired,"missing cancellation");
                expired(probe.previous);
                probe.phase=Phase.ALLOW;
            }
            case "partial" -> {
                require(!probe.failed && probe.phase==Phase.ABSORBED,"missing retry");
                expired(probe.previous);
                probe.phase=Phase.PARTIAL;
                probe.witness("partial ready");
            }
            case "cleanup" -> {
                probe.stop();
                require(!probe.failed && probe.phase==Phase.FINISHED,"incomplete pickup sequence");
                expired(probe.previous);
                probe.witness("cleanup");
            }
            default -> throw new IllegalArgumentException(args[1]);
        }
    }
    private void stop() {
        HandlerList.unregisterAll(this);
        if (active==this) active=null;
        for (var handlers:new HandlerList[]{InventoryPickupItemEvent.getHandlerList(),
                PlayerQuitEvent.getHandlerList(),PluginDisableEvent.getHandlerList()})
            for (var entry:handlers.getRegisteredListeners())
                require(entry.getListener()!=this,"listener survived cleanup");
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        if (event.getPlayer()==player) stop();
    }
    @EventHandler public void disable(PluginDisableEvent event) {
        if (event.getPlugin()==plugin) stop();
    }

    private static void expired(InventoryPickupItemEvent event) {
        try {
            event.getItem().getItemStack();
            throw new AssertionError("Hopper pickup item survived dispatch");
        } catch (IllegalStateException expected) { /* callback-scoped item */ }
        try {
            event.getInventory().getItem(0);
            throw new AssertionError("Hopper inventory survived dispatch");
        } catch (IllegalStateException expected) { /* callback-scoped inventory */ }
    }
    private static void stack(ItemStack item,Material type,int count) {
        require(item!=null && item.getType()==type && item.getAmount()==count,"expected "+count+" "+type);
    }
    private void inventory(Inventory hopper,boolean partial) {
        var at=hopper.getLocation();
        require(hopper.getType()==InventoryType.HOPPER && hopper.getSize()==5 && at!=null &&
                at.getWorld()==player.getWorld() && at.getX()==8 && at.getY()==70 && at.getZ()==12,
                "inventory type, size or position");
        try {
            hopper.setItem(0,new ItemStack(Material.EMERALD));
            throw new AssertionError("Hopper inventory accepted a write");
        } catch (UnsupportedOperationException expected) { /* vanilla owns the transfer */ }
        if (partial) {
            var copy=hopper.getItem(0);
            stack(copy,Material.DIAMOND,63);
            copy.setAmount(1);
            stack(hopper.getItem(0),Material.DIAMOND,63);
            for (int i=1;i<5;i++) stack(hopper.getItem(i),Material.COBBLESTONE,64);
        } else {
            for (int i=0;i<5;i++) {
                var slot=hopper.getItem(i);
                require(slot==null || slot.getType()==Material.AIR,"nonempty initial slot "+i);
            }
        }
    }
    @EventHandler public void pickup(InventoryPickupItemEvent event) {
        var item=event.getItem();
        var id=item.getUniqueId();
        if (!WHOLE.equals(id) && !PARTIAL.equals(id) && !EXTRA.equals(id)) return;
        if (failed) { event.setCancelled(true);return; }
        try {
            require(active==this && Bukkit.isPrimaryThread() && !event.isAsynchronous() && !event.isCancelled() &&
                    Bukkit.getPlayer(player.getUniqueId())==player,"callback or session");
            boolean first=previous==null;
            if (!first) expired(previous);
            boolean partial=PARTIAL.equals(id);
            require(switch (phase) {
                case CONTROL -> !partial;
                case PAIR -> !partial && first;
                case DENY, ALLOW -> WHOLE.equals(id);
                case PARTIAL -> partial;
                default -> false;
            },"unexpected "+phase);
            var at=item.getLocation();
            require(item.getType()==EntityType.DROPPED_ITEM && item.getPickupDelay()==32767 &&
                    at.getWorld()==player.getWorld() && at.getX()==8.5 && at.getY()==71.25 && at.getZ()==12.5,
                    "ground item type, delay or position");
            require(OWNER.equals(item.getOwner()) && THROWER.equals(item.getThrower()),"ground owner or thrower");
            int numeric=item.getEntityId();
            if (WHOLE.equals(id) && entityId==0) entityId=numeric;
            require(numeric>0 && (WHOLE.equals(id) ? numeric==entityId : numeric!=entityId),"ground entity identity");
            var offered=item.getItemStack();
            stack(offered,Material.DIAMOND,partial ? 2 : 3);
            offered.setAmount(17);
            stack(item.getItemStack(),Material.DIAMOND,partial ? 2 : 3);
            inventory(event.getInventory(),partial);
            if (phase==Phase.CONTROL) {
                event.setCancelled(true);
                if (first) {
                    previous=event;
                    firstControl=id;
                    controlTick=at.getWorld().getGameTime();
                    return;
                }
                require(previous.isCancelled() && !id.equals(firstControl) && at.getWorld().getGameTime()==controlTick,
                        "expected two different cancelled candidates in one tick");
            }
            previous=event;
            if (phase==Phase.CONTROL || phase==Phase.PAIR) {
                var power=player.getWorld().getBlockAt(9,70,12);
                require(power.getType()==Material.AIR,"unexpected power source");
                power.setType(Material.REDSTONE_BLOCK,true);
                if (phase==Phase.CONTROL) {
                    phase=Phase.CHECKED;
                    witness("both cancelled");
                    return;
                }
                // On the second scan, power on the first uncancelled event and
                // leave the remaining candidate without any pickup listener.
                var handlers=InventoryPickupItemEvent.getHandlerList();
                handlers.unregister(this);
                require(handlers.getRegisteredListeners().length==0,"pickup listener still present");
                Bukkit.getScheduler().runTask(plugin,()->{
                    if (active!=this || failed) return;
                    require(Bukkit.getPlayer(player.getUniqueId())==player && !event.isCancelled() &&
                            power.getType()==Material.REDSTONE_BLOCK,"powered scan or session");
                    expired(event);
                    phase=Phase.SEALED;
                    witness("sealed");
                });
            } else if (phase==Phase.DENY) {
                // Vanilla can retry every tick. Only the driver's explicit command releases this UUID.
                event.setCancelled(true);
                if (first) {
                    witness("denied");
                    Bukkit.getScheduler().runTask(plugin,()->{
                        if (active!=this || failed) return;
                        expired(event);
                        retired=true;
                        witness("retired");
                    });
                }
            } else {
                phase=partial ? Phase.FINISHED : Phase.ABSORBED;
                witness(partial ? "partial" : "allowed");
            }
        } catch (RuntimeException | Error failure) {
            failed=true;
            event.setCancelled(true);
            throw failure;
        }
    }
}

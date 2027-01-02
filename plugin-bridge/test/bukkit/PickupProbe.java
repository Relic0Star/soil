package check.welcome;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.inventory.ItemStack;

/** Separate UUID ranges identify single drops, same-tick pairs and Forge interventions. */
@SuppressWarnings("deprecation")
final class PickupProbe implements Listener {
    private static final long PREFIX=0x534f494c00000000L;
    private static final UUID THROWER=new UUID(PREFIX,77);
    private final Welcome plugin;
    private final int[] entityIds=new int[5];
    private Player session;
    private Item pending;
    private int next=1;
    private boolean retry,tail,rewarded,failed;
    private final boolean[] pairStarted=new boolean[2];

    PickupProbe(Welcome plugin) { this.plugin=plugin; }

    @EventHandler public void legacy(PlayerPickupItemEvent event) {
        observe(event.getPlayer(),event.getItem(),event.getRemaining(),event,true);
    }

    @EventHandler public void modern(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player)
            observe(player,event.getItem(),event.getRemaining(),event,false);
    }

    private static void require(boolean ok,String message) {
        if (!ok) throw new AssertionError("Pickup probe "+message);
    }

    private void pair(Player player,Item item,int remaining,Cancellable event,boolean legacy,int id) {
        int round=(id-5)/2;
        String action=round==0 ? "teleport" : "spectator";
        int numeric=item.getEntityId();
        // Record every unexpected follow-up without vetoing it. The client also checks
        // the native inventory and both ground entities after the collision pass.
        plugin.getLogger().info("WITNESS pair "+action+" "+(legacy?"player":"entity")+" "+id+" "+numeric);
        if (pairStarted[round]) return;
        pairStarted[round]=true;
        require(legacy && !event.isCancelled() && remaining==0 && Bukkit.isPrimaryThread() &&
                player==session && Bukkit.getPlayer(player.getUniqueId())==player &&
                player.getGameMode()==GameMode.SURVIVAL && player.getName().equals("SoilTester"),"pair session");
        var stack=item.getItemStack();
        var drop=item.getLocation();
        var origin=player.getLocation();
        boolean emerald=(id&1)!=0;
        require(numeric>0 && item.getPickupDelay()==0 && player.getUniqueId().equals(item.getOwner()) &&
                THROWER.equals(item.getThrower()) && drop.getWorld()==origin.getWorld() &&
                drop.getX()==26.5 && drop.getY()==64.25 && drop.getZ()==21.5 &&
                stack.getType()==(emerald?Material.EMERALD:Material.QUARTZ) && stack.getAmount()==(emerald?2:3),
                "pair drop");
        require(origin.getX()==26.5 && origin.getY()==64 && origin.getZ()==21.5 &&
                player.getInventory().isEmpty(),"pair origin");
        if (round==0) {
            var destination=origin.clone().subtract(8,0,0);
            require(player.teleport(destination,TeleportCause.COMMAND) &&
                    player.getLocation().distanceSquared(destination)<1.0e-6,"pair teleport");
        } else {
            player.setGameMode(GameMode.SPECTATOR);
            require(player.getGameMode()==GameMode.SPECTATOR && player.getLocation().distanceSquared(origin)<1.0e-6,
                    "pair spectator");
        }
    }

    private void observe(Player player,Item item,int remaining,Cancellable event,boolean legacy) {
        var uuid=item.getUniqueId();
        long suffix=uuid.getLeastSignificantBits();
        if (uuid.getMostSignificantBits()==PREFIX && suffix>=81 && suffix<=83)
            throw new AssertionError("Unexpected Bukkit pickup after Forge intervention "+suffix);
        if (uuid.getMostSignificantBits()==PREFIX && (suffix==84 || suffix==85)) {
            // Record each unexpected preview without changing the native pickup.
            String scenario=suffix==84 ? "spectator" : "partial";
            plugin.getLogger().info("WITNESS forge "+scenario+" pickup "+(legacy ? "player" : "entity"));
            return;
        }
        if (uuid.getMostSignificantBits()==PREFIX && suffix>=5 && suffix<=8) {
            pair(player,item,remaining,event,legacy,(int)suffix);
            return;
        }
        if (uuid.getMostSignificantBits()!=PREFIX || suffix<1 || suffix>4) return;
        // A broken cancellation or a full inventory can cause another touch every tick.
        if (failed) { event.setCancelled(true);return; }
        try {
            int id=(int)suffix;
            if (id==3 && rewarded) {
                // Stop the very next touch, including its legacy stage, before another reward is possible.
                event.setCancelled(true);
                item.setPickupDelay(32767);
                throw new AssertionError("Pickup probe repeated whole pickup after reward");
            }
            require(id==next && !event.isCancelled() && (legacy ? pending==null : pending==item),"event order");
            if (session==null) session=player;
            require(Bukkit.isPrimaryThread() && player==session && player.getName().equals("SoilTester") &&
                    Bukkit.getPlayer(player.getUniqueId())==player && player.getGameMode()==GameMode.SURVIVAL,
                    "player session");
            var loc=item.getLocation();
            require(item.getType()==EntityType.DROPPED_ITEM && player.getUniqueId().equals(item.getOwner()) &&
                    THROWER.equals(item.getThrower()) && loc.getWorld()==player.getWorld() &&
                    loc.getX()==26.5 && loc.getY()==64.25 && loc.getZ()==21.5 && item.getPickupDelay()==0,
                    "item identity, location or eligibility");
            int numeric=item.getEntityId();
            if (entityIds[id]==0) entityIds[id]=numeric;
            require(numeric>0 && entityIds[id]==numeric,"changed entity id");
            for (int i=1;i<id;i++) require(entityIds[i]!=numeric,"reused entity id");

            var inventory=player.getInventory();
            var hand=inventory.getItemInMainHand();
            require(inventory.getHeldItemSlot()==0,"selection");
            if (id==4) {
                var second=inventory.getItem(1);
                require(hand.getType()==Material.AMETHYST_SHARD && hand.getAmount()==(tail ? 64 : 61) &&
                        (tail ? second==null : second!=null && second.getType()==Material.COBBLESTONE &&
                                second.getAmount()==64),"partial or full inventory");
            } else require(hand.getType()==Material.AIR,"pickup already applied");
            int amount=id==4 ? (tail ? 5 : 3) : id+2;
            require(remaining==(id==4 && !tail ? 5 : 0),"ground remainder");
            var copy=item.getItemStack();
            require(copy.getType()==Material.AMETHYST_SHARD && copy.getAmount()==amount,"offered amount");
            copy.setAmount(1);
            require(item.getItemStack().getAmount()==amount,"shared mutable stack");

            if (id==3 && !legacy) {
                rewarded=true;
                require(inventory.addItem(new ItemStack(Material.GOLD_NUGGET,1)).isEmpty(),"reward rejected");
                var reward=inventory.getItem(0);
                require(reward!=null && reward.getType()==Material.GOLD_NUGGET && reward.getAmount()==1,
                        "reward not present before native pickup");
                plugin.getLogger().info("WITNESS gold reward for pickup "+numeric);
            }
            boolean veto=legacy ? id==1 && !retry : id==2;
            boolean partial=id==4 && !tail;
            if (veto) event.setCancelled(true);
            if (veto || !legacy && partial) {
                // Freeze until the harness has inspected the original entity and explicitly releases it.
                item.setPickupDelay(32767);
                require(item.getPickupDelay()==32767,"delay write");
            }
            if (legacy) {
                if (veto) retry=true;
                else pending=item;
            } else {
                pending=null;
                if (partial) tail=true;
                else next++;
            }
            plugin.getLogger().info("WITNESS pickup "+id+" "+(legacy ? "player" : "entity")+" "+
                    (veto ? "cancel" : "allow")+" "+amount+"+"+remaining+" "+numeric);
        } catch (RuntimeException | AssertionError failure) {
            failed=true;
            event.setCancelled(true);
            throw failure;
        }
    }
}

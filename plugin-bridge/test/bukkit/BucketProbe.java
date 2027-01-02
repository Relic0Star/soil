package check.welcome;

import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Each check follows a real use-item packet, before the driver changes either hand or basin. */
public final class BucketProbe implements Listener {
    private static final List<String> STEPS=List.of(
            "fill water deny","fill water edit","fill water meta","fill water hands","fill water allow",
            "empty water deny","empty water edit","empty water allow",
            "fill lava deny","fill lava allow","empty lava deny","empty lava allow");
    private static BucketProbe active;
    private final Welcome plugin;
    private final Player player;
    private final World world;
    private int next;
    private String step;
    private ItemStack offered;
    private boolean failed;

    private BucketProbe(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
        world=player.getWorld();
    }
    private static void require(boolean ok,String detail) {
        if (!ok) throw new AssertionError("Bucket probe "+detail);
    }
    private void witness(String text) { plugin.getLogger().info("WITNESS bucketprobe "+text); }
    private void stop() {
        HandlerList.unregisterAll(this);
        if (active==this) active=null;
    }
    @EventHandler public void quit(PlayerQuitEvent event) { if (event.getPlayer()==player) stop(); }
    @EventHandler public void disable(PluginDisableEvent event) { if (event.getPlugin()==plugin) stop(); }

    public static void command(Welcome plugin,Player player,String[] args) {
        require(Boolean.getBoolean("soilcheck.clicks") && Bukkit.isPrimaryThread() &&
                player.getName().equals("SoilTester") && Bukkit.getPlayer(player.getUniqueId())==player &&
                args.length>=2 && args[0].equals("bucketprobe"),"command or session");
        var probe=active;
        require(probe==null || probe.plugin==plugin && probe.player==player,"stale session");
        if (args.length==2 && args[1].equals("cleanup")) {
            if (probe!=null) probe.stop();
            plugin.getLogger().info("WITNESS bucketprobe cleanup");
            return;
        }
        if (args.length==2 && args[1].equals("setup")) {
            require(probe==null,"duplicate setup");
            probe=new BucketProbe(plugin,player);
            Bukkit.getPluginManager().registerEvents(probe,plugin);
            active=probe;
            probe.witness("ready");
            return;
        }
        require(probe!=null && !probe.failed,"missing setup or failed listener");
        if (args.length==2 && args[1].equals("check")) {
            require(probe.offered!=null,"missing callback");
            // A retained event stack must never alias an item delivered by the native action.
            probe.offered.setAmount(7);
            probe.state(true);
            if (probe.step.endsWith(" hands")) {
                probe.moveBucket(true);
                probe.state(false);
            }
            probe.witness("checked "+probe.step);
            probe.offered=null;
            probe.step=null;
            probe.next++;
            return;
        }
        require(probe.step==null,"unchecked action");
        if (args.length==2 && args[1].equals("verify")) {
            require(probe.next==STEPS.size(),"incomplete sequence");
            probe.stop();
            probe.witness("verified");
            return;
        }
        require(args.length==4 && probe.next<STEPS.size() &&
                STEPS.get(probe.next).equals(args[1]+" "+args[2]+" "+args[3]),"unexpected step");
        probe.step=STEPS.get(probe.next);
        probe.state(false);
        probe.witness("armed "+probe.step);
    }

    private boolean fill() { return step.startsWith("fill "); }
    private boolean water() { return step.contains(" water "); }
    private Material full() { return water() ? Material.WATER_BUCKET : Material.LAVA_BUCKET; }
    private static boolean one(ItemStack item,Material type) {
        return item!=null && item.getType()==type && item.getAmount()==1;
    }
    // One write in each direction keeps both hands consistent in the player menu.
    private void moveBucket(boolean restore) {
        var inventory=player.getInventory();
        var slots=inventory.getContents();
        for (int i=1;i<40;i++) require(slots[i]==null,"unexpected item in slot "+i);
        if (restore) {
            slots[0]=slots[40];
            slots[40]=null;
        } else {
            slots[40]=slots[0];
            slots[0]=new ItemStack(Material.EMERALD);
        }
        inventory.setContents(slots);
    }
    private Block state(boolean after) {
        require(player.getWorld()==world && player.getGameMode()==GameMode.SURVIVAL,"world or mode "+step);
        boolean source=fill()!=(after && step.endsWith(" allow"));
        var cell=world.getBlockAt(water() ? 8 : 12,73,11);
        var fluid=water() ? Material.WATER : Material.LAVA;
        require(cell.getRelative(BlockFace.DOWN).getType()==Material.STONE &&
                cell.getType()==(source ? fluid : Material.AIR) &&
                (!source || cell.getBlockData().getAsString().endsWith("[level=0]")),"basin "+step);
        var inventory=player.getInventory();
        var main=inventory.getItemInMainHand();
        var off=inventory.getItemInOffHand();
        require(inventory.getHeldItemSlot()==0 && !main.hasItemMeta() && !off.hasItemMeta(),"selection or tags "+step);
        if (after && step.endsWith(" hands"))
            require(one(main,Material.EMERALD) && one(off,Material.BUCKET),"listener hands "+step);
        else require(one(water() ? main : off,source ? Material.BUCKET : full()) &&
                (water() ? off : main).getType()==Material.AIR,"hands "+step);
        return cell;
    }

    @EventHandler public void fill(PlayerBucketFillEvent event) { use(event,true); }
    @EventHandler public void empty(PlayerBucketEmptyEvent event) { use(event,false); }
    private void use(PlayerBucketEvent event,boolean filling) {
        if (event.getPlayer()!=player) return;
        try {
            require(active==this && !failed && step!=null && offered==null && filling==fill() &&
                    Bukkit.isPrimaryThread() && !event.isAsynchronous() && !event.isCancelled() &&
                    Bukkit.getPlayer(player.getUniqueId())==player,"unexpected callback "+step);
            var cell=state(false);
            require(cell.equals(event.getBlock()) && event.getBlockFace()==BlockFace.UP &&
                    (filling ? cell : cell.getRelative(BlockFace.DOWN)).equals(event.getBlockClicked()) &&
                    event.getHand()==(water() ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND) &&
                    event.getBucket()==(filling ? Material.BUCKET : full()) &&
                    one(event.getItemStack(),filling ? full() : Material.BUCKET) &&
                    !event.getItemStack().hasItemMeta(),"event fields "+step);
            offered=event.getItemStack();
            if (step.endsWith(" deny")) event.setCancelled(true);
            if (step.endsWith(" edit")) {
                if (filling) offered.setAmount(2);
                else event.setItemStack(new ItemStack(Material.EMERALD));
                require(!event.isCancelled() && (filling ? event.getItemStack().getAmount()==2 :
                        one(event.getItemStack(),Material.EMERALD)),"result edit "+step);
                state(false);
            } else if (step.endsWith(" meta")) {
                var meta=offered.getItemMeta();
                meta.setCustomModelData(831);
                require(offered.setItemMeta(meta) && !event.isCancelled() && one(event.getItemStack(),full()) &&
                        event.getItemStack().getItemMeta().getCustomModelData()==831,"metadata edit "+step);
                state(false);
            } else if (step.endsWith(" hands")) {
                moveBucket(false);
                require(!event.isCancelled() && one(event.getItemStack(),full()),"listener hand change");
                state(true);
            }
            witness("seen "+step);
        } catch (RuntimeException | Error failure) {
            failed=true;
            event.setCancelled(true);
            throw failure;
        }
    }
}

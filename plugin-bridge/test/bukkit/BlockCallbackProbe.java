package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Changes made by a listener must not be consumed by the original player action. */
public final class BlockCallbackProbe implements Listener {
    private final Welcome owner;
    BlockCallbackProbe(Welcome owner) { this.owner=owner; }

    private boolean target(Block b,int y) {
        if (b==null || b.getZ()!=16 || b.getY()!=y) return false;
        if (b.getX()==19 || b.getX()==23) {
            owner.getLogger().info("WITNESS callback unexpected Bukkit event "+b.getX());
            throw new AssertionError("Native offhand stack reached Bukkit");
        }
        return b.getX()>=20 && b.getX()<=22;
    }
    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected block callback state");
    }
    private void witness(Player p,String action) {
        require(Bukkit.isPrimaryThread() && p.getName().equals("SoilTester") && Bukkit.getPlayer(p.getUniqueId())==p);
        owner.getLogger().info("WITNESS callback "+action);
    }
    @EventHandler public void click(PlayerInteractEvent e) {
        var b=e.getClickedBlock();
        if (!target(b,63) && !target(b,64)) return;
        boolean breaking=b.getX()==20;
        require(b.getType()==Material.STONE && b.getY()==(breaking?64:63) && e.getHand()==EquipmentSlot.HAND &&
                e.getAction()==(breaking?Action.LEFT_CLICK_BLOCK:Action.RIGHT_CLICK_BLOCK) &&
                e.getBlockFace()==(breaking?BlockFace.SOUTH:BlockFace.UP));
        witness(e.getPlayer(),"click "+b.getX());
    }
    @EventHandler public void replace(BlockBreakEvent e) {
        var b=e.getBlock();
        if (!target(b,64)) return;
        require(b.getX()==20 && b.getType()==Material.STONE && !e.isCancelled() &&
                e.getPlayer().getGameMode()==GameMode.CREATIVE);
        b.setType(Material.ANDESITE,false);
        require(b.getType()==Material.ANDESITE);
        witness(e.getPlayer(),"replaced target");
    }
    @EventHandler public void place(BlockPlaceEvent e) {
        var b=e.getBlockPlaced();
        if (!target(b,64)) return;
        var player=e.getPlayer();
        boolean swap=b.getX()==21;
        var material=swap?Material.GLASS:Material.BRICKS;
        require((swap || b.getX()==22) && player.getGameMode()==GameMode.SURVIVAL && !e.isCancelled() &&
                e.canBuild() && e.getHand()==EquipmentSlot.HAND && e.getBlockReplacedState().getType()==Material.AIR &&
                b.getType()==material && e.getBlockAgainst().getFace(b)==BlockFace.UP &&
                e.getItemInHand().getType()==material && e.getItemInHand().getAmount()==2);
        if (swap) {
            player.getInventory().setItemInMainHand(new ItemStack(Material.BRICKS,2));
            witness(player,"replaced hand");
        } else {
            // A later Forge rollback would overwrite a write to this pending cell.
            try {
                b.setType(Material.ANDESITE,false);
                throw new AssertionError("Pending placement was writable");
            } catch (IllegalStateException expected) {
                require(expected.getMessage().contains("pending Forge placement"));
            }
            require(b.getType()==Material.BRICKS);
            witness(player,"protected pending cell");
        }
    }
}

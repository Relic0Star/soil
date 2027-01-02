package check.welcome;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;

/** A survival player mines one stone position four times on the disposable server. */
final class BreakDropsProbe implements Listener {
    private final Welcome plugin;
    private int calls;

    BreakDropsProbe(Welcome plugin) { this.plugin=plugin; }

    static boolean matches(BlockBreakEvent event) {
        var block=event.getBlock();
        return Boolean.getBoolean("soilcheck.clicks") && block.getX()==12 && block.getY()==64 && block.getZ()==12;
    }

    @EventHandler(priority=EventPriority.LOW)
    public void breakStone(BlockBreakEvent event) {
        if (!matches(event)) return;
        var player=event.getPlayer();
        if (!Bukkit.isPrimaryThread() || !player.getName().equals("SoilTester") ||
                Bukkit.getPlayer(player.getUniqueId())!=player || player.isOp() ||
                player.getGameMode()!=GameMode.SURVIVAL || player.getWorld()!=event.getBlock().getWorld() ||
                player.getInventory().getItemInMainHand().getType()!=Material.DIAMOND_PICKAXE ||
                event.getBlock().getType()!=Material.STONE || event.isCancelled() ||
                !event.isDropItems() || event.getExpToDrop()!=0)
            throw new AssertionError("Unexpected break context or stale decision");

        String stage=switch (++calls) {
            case 1 -> "suppress";
            case 2 -> "normal";
            case 3 -> "cancel";
            case 4 -> "after";
            default -> throw new AssertionError("Repeated break callback");
        };
        if (calls==1 || calls==3) {
            event.setDropItems(false);
            event.setExpToDrop(7);
            if (calls==3) event.setCancelled(true);
        }
        plugin.getLogger().info("WITNESS break drops "+stage);
    }
}

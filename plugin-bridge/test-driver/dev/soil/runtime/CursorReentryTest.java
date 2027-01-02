package dev.soil.runtime;

import dev.soil.contract.Bridge.StackData;
import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** An item getter can change the pending cursor through the other Bukkit entry point. */
final class CursorReentryTest {
    static void check(BridgeTest h) throws Exception {
        var manager=Bukkit.getPluginManager();
        var plugin=Objects.requireNonNull(manager.getPlugin("SoilWelcome"));
        var player=Objects.requireNonNull(Bukkit.getPlayer(h.user));
        var top=PluginAccess.call(plugin,()->Bukkit.createInventory(null,9));
        for (boolean viaView:new boolean[]{true,false}) {
            var entry=viaView ? "setCursor" : "setItemOnCursor";
            var old=Objects.requireNonNull(player.openInventory(top));
            var window=h.window;
            old.setCursor(new ItemStack(Material.STONE,3));
            var probe=new Listener() {
                InventoryView pending;
                ItemStack nested;
                boolean read,isolated,rejected;
                @EventHandler public void open(InventoryOpenEvent event) {
                    pending=event.getView();
                    var stale=new ItemStack(Material.DIAMOND,7) {
                        @Override public int getAmount() {
                            if (!read) {
                                read=true;
                                var fresh=new ItemStack(Material.EMERALD,5);
                                if (viaView) player.setItemOnCursor(fresh);
                                else pending.setCursor(fresh);
                                nested=viaView ? pending.getCursor() : player.getItemOnCursor();
                                isolated=h.window==window && h.cursor.equals(new StackData("minecraft:stone",3,""));
                            }
                            return super.getAmount();
                        }
                    };
                    rejected=BridgeTest.rejectsSession(()->{
                        if (viaView) pending.setCursor(stale);
                        else player.setItemOnCursor(stale);
                    });
                }
            };
            try {
                manager.registerEvents(probe,plugin);
                var opened=player.openInventory(top);
                h.require(probe.read && probe.isolated && probe.nested!=null && probe.nested.getType()==Material.EMERALD &&
                        probe.nested.getAmount()==5,"PENDING_CURSOR_GETTER "+entry);
                h.require(opened!=null && opened==probe.pending && opened!=old && player.getOpenInventory()==opened &&
                        h.window!=null && h.window!=window &&
                        h.cursor.equals(new StackData("minecraft:emerald",5,"")) && probe.rejected,
                        "PENDING_CURSOR_REENTRY "+entry);
                opened.setCursor(null);
                h.require(h.cursor.equals(StackData.EMPTY) && player.getItemOnCursor().getType()==Material.AIR,
                        "PENDING_CURSOR_RECOVERY "+entry);
                var active=new ItemStack(Material.DIAMOND,7) {
                    boolean changed;
                    @Override public int getAmount() {
                        if (!changed) {
                            changed=true;
                            opened.setCursor(new ItemStack(Material.APPLE,2));
                        }
                        return super.getAmount();
                    }
                };
                h.require(BridgeTest.rejectsSession(()->player.setItemOnCursor(active)) && active.changed &&
                        h.cursor.equals(new StackData("minecraft:apple",2,"")),"ACTIVE_CURSOR_REENTRY "+entry);
                opened.setCursor(null);
            } finally {
                HandlerList.unregisterAll(probe);
                if (h.window!=null) player.closeInventory();
            }
        }
    }
}

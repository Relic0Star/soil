package dev.soil.runtime;

import dev.soil.contract.Bridge.StackData;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

final class TransferReentryTest {
    static void check(BridgeTest h) throws Exception {
        var inv=Objects.requireNonNull(Bukkit.getPlayer(h.user)).getInventory();
        h.require(inv.isEmpty(),"transfer reentry starts with an empty inventory");
        for (String action:List.of("addItem","removeItem","remove")) {
            try {
                inv.setItem(0,new ItemStack(Material.DIAMOND,4));
                inv.setItem(1,new ItemStack(Material.APPLE,4));
                // Stage a change to slot 1 before the second request replaces its own source.
                var first=new ItemStack(Material.APPLE,2);
                var second=new ItemStack(Material.DIAMOND,action.equals("remove") ? 4 : 2) {
                    boolean replaced;
                    @Override public boolean hasItemMeta() {
                        if (!replaced) {
                            inv.setItem(0,new ItemStack(Material.EMERALD,5));
                            replaced=true;
                        }
                        return super.hasItemMeta();
                    }
                };
                boolean rejected=BridgeTest.rejectsSession(()->{
                    if (action.equals("addItem")) inv.addItem(first,second);
                    else if (action.equals("remove")) inv.remove(second);
                    else inv.removeItem(first,second);
                });
                h.require(second.replaced && rejected,action+" must reject a source replaced during metadata encoding");
                h.require(h.item(h.user,0).equals(new StackData("minecraft:emerald",5,"")),
                        action+" overwrote the nested replacement with stale diamonds");
                h.require(h.item(h.user,1).equals(new StackData("minecraft:apple",4,"")) &&
                        IntStream.range(2,inv.getSize()).allMatch(i->h.item(h.user,i).equals(StackData.EMPTY)),
                        action+" partially committed the stale batch or duplicated its items");
            } finally { inv.clear(); }
        }
    }
}

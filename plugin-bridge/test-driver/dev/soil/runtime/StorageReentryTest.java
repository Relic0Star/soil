package dev.soil.runtime;

import dev.soil.contract.Bridge.StackData;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

final class StorageReentryTest {
    private static boolean matches(BridgeTest h,Map<Integer,StackData> expected) {
        for (int slot=0;slot<41;slot++)
            if (!h.item(h.user,slot).equals(expected.getOrDefault(slot,StackData.EMPTY))) return false;
        return true;
    }
    static void check(BridgeTest h) throws Exception {
        var inv=Objects.requireNonNull(Bukkit.getPlayer(h.user)).getInventory();
        var apples=new StackData("minecraft:apple",2,"");
        var emeralds=new StackData("minecraft:emerald",5,"");
        var diamonds=new StackData("minecraft:diamond",7,"");
        var stone=new StackData("minecraft:stone",3,"");
        h.require(inv.isEmpty(),"storage reentry starts with an empty fixture");
        try {
            for (boolean batch:List.of(false,true)) {
                h.items(h.user,Map.of(0,apples,1,apples,2,apples,35,apples,40,apples));
                var stale=new ItemStack(Material.STONE,3) {
                    boolean written;
                    @Override public int getAmount() {
                        if (!written) {
                            inv.setItem(1,new ItemStack(Material.EMERALD,5));
                            written=true;
                        }
                        return super.getAmount();
                    }
                };
                // In a batch, slot 2 changes slot 1 after slot 0 and slot 1 were encoded.
                Runnable write=batch ? ()->inv.setStorageContents(new ItemStack[]{
                        new ItemStack(Material.DIAMOND,7),new ItemStack(Material.DIAMOND,7),stale})
                        : ()->inv.setItem(1,stale);
                boolean rejected=BridgeTest.rejectsSession(write);
                String marker=batch ? "STORAGE_REENTRY_BATCH" : "STORAGE_REENTRY_SINGLE";
                h.require(stale.written && rejected && matches(h,Map.of(0,apples,1,emeralds,2,apples,35,apples,40,apples)),marker);
                write.run();
                h.require(matches(h,batch ? Map.of(0,diamonds,1,diamonds,2,stone,40,apples)
                        : Map.of(0,apples,1,stone,2,apples,35,apples,40,apples)),marker+" retry");
            }
            inv.clear();
            inv.setItem(0,new ItemStack(Material.APPLE,2));
            var switching=new ItemStack(Material.STONE) {
                @Override public int getAmount() {
                    inv.setHeldItemSlot(1);
                    return super.getAmount();
                }
            };
            h.require(BridgeTest.rejectsSession(()->inv.setItemInMainHand(switching)) &&
                    inv.getHeldItemSlot()==1 && matches(h,Map.of(0,apples)),"STORAGE_REENTRY_HAND");
        } finally { inv.setHeldItemSlot(0);inv.clear(); }
    }
}

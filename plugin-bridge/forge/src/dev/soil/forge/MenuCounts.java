package dev.soil.forge;

import dev.soil.contract.Bridge.StackData;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** Vanilla can debit the source before constructing a split stack. A Forge
 * capability can depend on its new count, even if both inputs were ordinary. */
final class MenuCounts {
    private MenuCounts() {}

    // Probe only counts that change. A copy of the existing native stack can
    // retain its old dispatcher, so use the same constructor as a future open.
    static boolean fits(ForgeHost host,StackData data,int amount) {
        if (amount==0) return true;
        if (amount<0 || data.nativeOnly()) return false;
        if (amount==data.amount()) return true;
        try {
            return host.stack(new StackData(data.key(),amount,data.tag())).getCount()==amount;
        } catch (IllegalArgumentException | UnsupportedOperationException rejected) {
            return false;
        }
    }

    static boolean allowed(ForgeHost host,ServerPlayer player,ForgeMenus.PluginMenu menu,int raw,int button,ClickType action,
                           StackData current,StackData cursor) {
        int n=current.amount(),held=cursor.amount();
        if (raw<0) return action!=ClickType.PICKUP || button!=1 || held<2 ||
                fits(host,cursor,held-1) && fits(host,cursor,1);
        var slot=menu.getSlot(raw);
        var item=slot.getItem();
        var carried=menu.getCarried();
        switch (action) {
            case CLONE:
                return held>0 || n==0 || !player.getAbilities().instabuild || fits(host,current,item.getMaxStackSize());
            case QUICK_MOVE:
                return n==0 || shift(host,menu,raw,item,current);
            case PICKUP_ALL:
                return held==0 || n>0 || collect(host,player,menu,button,carried,cursor);
            case THROW:
                return button!=0 || held>0 || n<2 || fits(host,current,n-1) && fits(host,current,1);
            case PICKUP:
                if (held==0) return button==0 || n<2 || fits(host,current,n/2) && fits(host,current,(n+1)/2);
                if (n>0 && !ItemStack.isSameItemSameTags(item,carried)) return true;
                int added=Math.min(button==0 ? held : 1,slot.getMaxStackSize(carried)-n);
                return added<=0 || fits(host,cursor,held-added) && fits(host,n==0 ? cursor : current,n+added);
            default:
                return true;
        }
    }

    private static boolean shift(ForgeHost host,ForgeMenus.PluginMenu menu,int raw,ItemStack item,StackData source) {
        // ChestMenu fills matching stacks before the first empty slot. Player
        // slots are visited in reverse. No slots are written during this pass.
        int top=menu.getRowCount()*9,left=source.amount();
        boolean toTop=raw>=top;
        int size=toTop ? top : 36;
        if (menu.slots.size()!=top+36) return false;
        if (item.isStackable()) for (int i=0;i<size && left>0;i++) {
            var slot=menu.getSlot(toTop ? i : top+35-i);
            var other=slot.getItem();
            if (other.isEmpty() || !ItemStack.isSameItemSameTags(item,other)) continue;
            int have=other.getCount();
            int moved=Math.min(left,Math.min(slot.getMaxStackSize(),item.getMaxStackSize())-have);
            if (moved<=0) continue;
            if (!fits(host,host.stackData(other),have+moved)) return false;
            left-=moved;
        }
        // Whether it stays at the source or moves into a fresh chest slot,
        // the residual count must still have a lossless representation.
        return fits(host,source,left);
    }

    private static boolean collect(ForgeHost host,ServerPlayer player,ForgeMenus.PluginMenu menu,int button,
                                   ItemStack item,StackData cursor) {
        int size=menu.slots.size(),amount=cursor.amount(),limit=item.getMaxStackSize();
        for (int pass=0;pass<2 && amount<limit;pass++) for (int i=0;i<size && amount<limit;i++) {
            var slot=menu.getSlot(button==0 ? i : size-1-i);
            var other=slot.getItem();
            if (other.isEmpty() || !AbstractContainerMenu.canItemQuickReplace(slot,item,true) ||
                    !slot.mayPickup(player) || !menu.canTakeItemForPickAll(item,slot)) continue;
            int n=other.getCount();
            if ((pass==1)!=(n==other.getMaxStackSize())) continue;
            int taken=Math.min(n,limit-amount);
            var source=host.stackData(other);
            if (source.nativeOnly() || !fits(host,source,n-taken) || !fits(host,source,taken)) return false;
            amount+=taken;
        }
        return fits(host,cursor,amount);
    }
}

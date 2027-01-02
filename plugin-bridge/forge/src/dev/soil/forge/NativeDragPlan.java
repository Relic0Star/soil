package dev.soil.forge;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.StackData;
import java.util.LinkedHashMap;
import java.util.Set;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;

/** Preview the multi-slot branch of Forge 47.4.32 doClick before its first slot write. */
final class NativeDragPlan {
    private NativeDragPlan() {}

    static Bridge.MenuDrag preview(ForgeHost host,ServerPlayer player,AbstractContainerMenu menu,int type,Set<Slot> slots) {
        if (slots.size()<2 || !AbstractContainerMenu.isValidQuickcraftType(type,player)) return null;
        var carried=menu.getCarried();
        if (carried.isEmpty() || carried.getCount()>carried.getMaxStackSize() ||
                type!=2 && carried.getCount()<slots.size()) return null;
        var before=host.stackData(carried);
        if (before.nativeOnly()) return null;
        var copy=carried.copy();
        if (!before.equals(host.stackData(copy))) return null;

        // Vanilla keeps the original divisor even if a selected slot is now full or ineligible.
        int share=AbstractContainerMenu.getQuickCraftPlaceCount(slots,type,copy);
        int left=before.amount();
        var changes=new LinkedHashMap<Integer,StackData>();
        for (var slot:slots) {
            if (slot==null || slot.getClass()!=Slot.class || slot.index<0 || slot.index>=menu.slots.size() ||
                    menu.getSlot(slot.index)!=slot) return null;
            if (!AbstractContainerMenu.canItemQuickReplace(slot,carried,true) ||
                    !slot.mayPlace(carried) || !menu.canDragTo(slot)) continue;
            var old=host.stackData(slot.getItem());
            if (old.nativeOnly()) return null;
            int limit=Math.min(copy.getMaxStackSize(),slot.getMaxStackSize(copy));
            int count=Math.min(old.amount()+share,limit);
            int added=count-old.amount();
            if (added<0 || type!=2 && added>left) return null;
            if (added==0) continue;
            var next=host.stackData(copy.copyWithCount(count));
            if (!next.equals(new StackData(before.key(),count,before.tag())) || !MenuCounts.fits(host,before,count)) return null;
            changes.put(slot.index,next);
            left-=added;
        }
        if (changes.isEmpty()) return null;
        // Creative fill can subtract more than the carried count. Vanilla treats that copy as empty.
        if (left>0 && !MenuCounts.fits(host,before,left)) return null;
        copy.setCount(left);
        var after=host.stackData(copy);
        if (!after.equals(left<=0 ? StackData.EMPTY : new StackData(before.key(),left,before.tag()))) return null;
        return new Bridge.MenuDrag(player.getUUID(),menu.containerId,type==1,before,after,changes);
    }
}

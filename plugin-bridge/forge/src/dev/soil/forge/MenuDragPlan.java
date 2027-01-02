package dev.soil.forge;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.StackData;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiPredicate;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** One plugin window's QUICK_CRAFT gesture. Only the end packet may move items. */
final class MenuDragPlan {
    enum Result { PENDING, REJECTED, APPLIED }
    private record Gesture(int type,long revision,StackData cursor,Map<Slot,StackData> slots) {}
    private Gesture pending;

    void reset() { pending=null; }

    /** All three outcomes consume the packet. Only a valid start or add remains pending. */
    Result handle(ForgeHost host,ForgeMenus menus,ServerPlayer player,ForgeMenus.PluginMenu menu,
                  int slot,int button,BiPredicate<Integer,Integer> singlePick) {
        // Consume the gesture even on a malformed packet, exception or reentrant close.
        var drag=pending;
        reset();
        int phase=AbstractContainerMenu.getQuickcraftHeader(button);
        int type=AbstractContainerMenu.getQuickcraftType(button);
        if (type>1 || button!=AbstractContainerMenu.getQuickcraftMask(phase,type) ||
                (phase!=1 && slot!=AbstractContainerMenu.SLOT_CLICKED_OUTSIDE) ||
                !menus.active(player,menu)) return Result.REJECTED;
        var carried=menu.getCarried();
        if (carried.isEmpty() || carried.getCount()>carried.getMaxStackSize()) return Result.REJECTED;
        var cursor=menus.transferable(carried);
        if (cursor.nativeOnly()) return Result.REJECTED;
        long revision=menus.revision(player,menu);
        if (phase==0) {
            if (drag!=null) return Result.REJECTED;
            pending=new Gesture(type,revision,cursor,new LinkedHashMap<>());
            return Result.PENDING;
        }
        if (drag==null || drag.type!=type || drag.revision!=revision || !drag.cursor.equals(cursor))
            return Result.REJECTED;
        if (phase==1) {
            if (slot<0 || slot>=menu.slots.size()) return Result.REJECTED;
            var target=menu.getSlot(slot);
            var old=menus.transferable(target.getItem());
            if (target.index!=slot || old.nativeOnly() || !eligible(menu,target,carried) ||
                    (!drag.slots.containsKey(target) && cursor.amount()<=drag.slots.size()))
                return Result.REJECTED;
            drag.slots.putIfAbsent(target,old);
            pending=drag;
            return Result.PENDING;
        }
        if (phase!=2 || drag.slots.isEmpty() || !unchanged(host,menu,drag)) return Result.REJECTED;
        if (drag.slots.size()==1) {
            // Vanilla converts a one-slot drag to PICKUP inside its private doClick.
            return singlePick.test(drag.slots.keySet().iterator().next().index,type)
                    ? Result.APPLIED : Result.REJECTED;
        }
        return distribute(host,menus,player,menu,drag);
    }

    private static boolean eligible(ForgeMenus.PluginMenu menu,Slot slot,ItemStack cursor) {
        return AbstractContainerMenu.canItemQuickReplace(slot,cursor,true) &&
                slot.mayPlace(cursor) && menu.canDragTo(slot);
    }

    private static boolean unchanged(ForgeHost host,ForgeMenus.PluginMenu menu,Gesture drag) {
        var carried=menu.getCarried();
        if (!drag.cursor.equals(host.stackData(carried))) return false;
        for (var entry:drag.slots.entrySet()) {
            var slot=entry.getKey();
            if (slot.index<0 || slot.index>=menu.slots.size() || menu.getSlot(slot.index)!=slot ||
                    !entry.getValue().equals(host.stackData(slot.getItem())) || !eligible(menu,slot,carried))
                return false;
        }
        return true;
    }

    private static Result distribute(ForgeHost host,ForgeMenus menus,ServerPlayer player,
                                     ForgeMenus.PluginMenu menu,Gesture drag) {
        var carried=menu.getCarried();
        int share=AbstractContainerMenu.getQuickCraftPlaceCount(drag.slots.keySet(),drag.type,carried);
        int left=drag.cursor.amount();
        var writes=new LinkedHashMap<Slot,ItemStack>();
        var changes=new LinkedHashMap<Integer,StackData>();
        for (var entry:drag.slots.entrySet()) {
            var slot=entry.getKey();
            int old=entry.getValue().amount();
            int limit=Math.min(carried.getMaxStackSize(),slot.getMaxStackSize(carried));
            int added=Math.min(share,limit-old);
            if (added<0 || added>left) return Result.REJECTED;
            if (added==0) continue;
            var next=carried.copyWithCount(old+added);
            var data=menus.transferable(next);
            if (!data.equals(new StackData(drag.cursor.key(),old+added,drag.cursor.tag()))) return Result.REJECTED;
            writes.put(slot,next);
            changes.put(slot.index,data);
            left-=added;
        }
        if (writes.isEmpty()) return Result.REJECTED;
        var remainder=left==0 ? ItemStack.EMPTY : carried.copyWithCount(left);
        var after=menus.transferable(remainder);
        if (!after.equals(left==0 ? StackData.EMPTY : new StackData(drag.cursor.key(),left,drag.cursor.tag())))
            return Result.REJECTED;

        // Listeners may close the window or make their own edits. Never undo those edits.
        int inventoryVersion=player.getInventory().getTimesChanged();
        if (!menus.bridge.menuDrag(new Bridge.MenuDrag(player.getUUID(),menu.token,drag.type==1,
                drag.cursor,after,Map.copyOf(changes))) || !menus.active(player,menu) ||
                menus.revision(player,menu)!=drag.revision ||
                player.getInventory().getTimesChanged()!=inventoryVersion || !unchanged(host,menu,drag))
            return Result.REJECTED;
        return menus.applyDrag(player,menu,writes,remainder) ? Result.APPLIED : Result.REJECTED;
    }
}

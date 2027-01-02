package dev.soil.runtime;

import dev.soil.contract.Bridge.MenuClick;
import dev.soil.contract.Bridge.StackData;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType.SlotType;
import org.bukkit.inventory.InventoryView;
import static org.bukkit.event.inventory.InventoryAction.*;

/** Classify a chest click from the server's pre-click stacks. Forge owns the transaction. */
final class MenuClicks {
    private MenuClicks() {}

    static InventoryClickEvent event(InventoryView view,MenuClick click) {
        var inventory=view.getTopInventory();
        int raw=click.slot(),button=click.button(),top=inventory.getSize();
        boolean outside=raw==InventoryView.OUTSIDE;
        // A chest exposes storage and the hotbar, not all 41 PlayerInventory slots.
        if ((!outside && (raw<0 || raw>=top+36)) || click.action()==null) return null;
        var current=type(click.current());
        var cursor=type(click.cursor());
        if (current==null || cursor==null || outside && current!=Material.AIR) return null;
        boolean occupied=current!=Material.AIR,carrying=cursor!=Material.AIR;
        boolean right=button==1;
        ClickType kind;
        InventoryAction action;
        switch (click.action()) {
            case "PICKUP" -> {
                if (button!=0 && !right) return null;
                kind=right ? ClickType.RIGHT : ClickType.LEFT;
                if (outside) action=!carrying ? NOTHING : right ? DROP_ONE_CURSOR : DROP_ALL_CURSOR;
                // Bundles implement secondary-click insertion and extraction outside the normal slot rules.
                else if (right && (cursor==Material.BUNDLE || current==Material.BUNDLE)) action=InventoryAction.UNKNOWN;
                else if (!occupied) action=!carrying ? NOTHING : right ? PLACE_ONE : PLACE_ALL;
                else if (!carrying) action=right ? PICKUP_HALF : PICKUP_ALL;
                else if (cursor!=current || !click.cursor().tag().equals(click.current().tag()))
                    action=SWAP_WITH_CURSOR;
                else {
                    int room=cursor.getMaxStackSize()-click.current().amount();
                    int place=Math.min(room,right ? 1 : click.cursor().amount());
                    action=place<=0 ? NOTHING : place==1 ? PLACE_ONE :
                            place==click.cursor().amount() ? PLACE_ALL : PLACE_SOME;
                }
            }
            case "QUICK_MOVE" -> {
                if (outside || button!=0 && !right) return null;
                kind=right ? ClickType.SHIFT_RIGHT : ClickType.SHIFT_LEFT;
                action=occupied ? MOVE_TO_OTHER_INVENTORY : NOTHING;
            }
            case "SWAP" -> {
                if (outside || button!=40 && (button<0 || button>8)) return null;
                var swap=type(click.swap());
                if (swap==null) return null;
                kind=button==40 ? ClickType.SWAP_OFFHAND : ClickType.NUMBER_KEY;
                if (!occupied && swap==Material.AIR) action=NOTHING;
                else if (occupied && raw<top && swap!=Material.AIR) action=HOTBAR_MOVE_AND_READD;
                else action=HOTBAR_SWAP;
            }
            case "PICKUP_ALL" -> {
                if (outside || button!=0 && !right) return null;
                kind=ClickType.DOUBLE_CLICK;
                action=NOTHING;
                if (carrying && !occupied && click.cursor().amount()<cursor.getMaxStackSize()) {
                    // A material match alone can include differently named or enchanted stacks.
                    var wanted=view.getCursor();
                    if (wanted==null || wanted.getType()!=cursor) return null;
                    if (inventory.containsAtLeast(wanted,1) || view.getBottomInventory().containsAtLeast(wanted,1))
                        action=COLLECT_TO_CURSOR;
                }
            }
            case "THROW" -> {
                if (button!=0 && !right) return null;
                if (outside) {
                    kind=right ? ClickType.RIGHT : ClickType.LEFT;
                    action=NOTHING;
                } else {
                    kind=right ? ClickType.CONTROL_DROP : ClickType.DROP;
                    action=!occupied || carrying ? NOTHING : right ? DROP_ALL_SLOT : DROP_ONE_SLOT;
                }
            }
            case "CLONE" -> {
                if (outside || button!=2) return null;
                kind=ClickType.MIDDLE;
                action=click.creative() && occupied && !carrying ? CLONE_STACK : NOTHING;
            }
            default -> { return null; }
        }
        SlotType slot=outside ? SlotType.OUTSIDE : raw>=top+27 ? SlotType.QUICKBAR : SlotType.CONTAINER;
        return new InventoryClickEvent(view,slot,raw,kind,action,kind==ClickType.NUMBER_KEY ? button : -1);
    }

    private static Material type(StackData data) {
        if (StackData.EMPTY.equals(data)) return Material.AIR;
        if (data==null || data.nativeOnly() || data.amount()<=0 || data.key()==null || data.tag()==null) return null;
        var type=Material.matchMaterial(data.key());
        return type!=null && !type.isLegacy() && type.isItem() && !type.isAir() &&
                type.getKey().toString().equals(data.key()) ? type : null;
    }
}

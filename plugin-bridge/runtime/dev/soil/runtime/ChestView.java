package dev.soil.runtime;

import dev.soil.contract.Bridge.ClosedChest;
import dev.soil.contract.Bridge.StackData;
import java.lang.reflect.Method;
import java.util.*;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.*;

/** A close callback may inspect the captured chest and the current player's inventory. */
final class ChestView extends InventoryView {
    private final GameApi api;
    private final Player player;
    private final ClosedChest chest;
    private final List<StackData> slots;
    private final Inventory top;
    private boolean retired;

    ChestView(GameApi api,Player player,ClosedChest chest) {
        this.api=api;
        this.player=Objects.requireNonNull(player);
        this.chest=chest;
        check();
        slots=List.copyOf(chest.items());
        if (slots.size()!=27 && slots.size()!=54) throw new IllegalArgumentException("Invalid chest size");
        top=PluginAccess.proxy(Inventory.class,"SoilChest{"+chest.containerId()+"}",this::read);
    }
    void retire() {
        api.owner();
        retired=true;
    }
    private void check() {
        api.owner();
        if (retired || api.current(chest.player())!=player) throw new IllegalStateException("Retired chest view");
    }
    private static UnsupportedOperationException readOnly() {
        return new UnsupportedOperationException("The closing chest view is read-only");
    }
    @Override public Inventory getTopInventory() { check();return top; }
    @Override public Inventory getBottomInventory() { check();return player.getInventory(); }
    @Override public Player getPlayer() { check();return player; }
    @Override public InventoryType getType() { check();return InventoryType.CHEST; }
    @Override public Component title() { check();return Component.text(chest.title()); }
    @Override public String getTitle() { check();return chest.title(); }
    @Override public String getOriginalTitle() { return getTitle(); }
    @Override public void setTitle(String title) { check();throw readOnly(); }
    @Override public void setItem(int raw,ItemStack item) { check();throw readOnly(); }
    @Override public ItemStack getItem(int raw) {
        check();
        // Paper counts all 41 player slots. A chest exposes only storage and the hotbar.
        if (raw>=countSlots()) throw new IllegalArgumentException("Not a chest window slot: "+raw);
        if (raw>=slots.size()+36) return null;
        return super.getItem(raw);
    }
    private ItemStack[] contents() {
        return slots.stream().map(api::stack).toArray(ItemStack[]::new);
    }
    private Object read(Object target,Method method,Object[] args) {
        check();
        return switch(method.getName()) {
            case "getType" -> InventoryType.CHEST;
            case "getSize" -> slots.size();
            case "getMaxStackSize" -> 64;
            case "getLocation" -> chest.location()==null ? null : api.location(chest.location());
            case "getHolder" -> null;
            case "getViewers" -> List.of(player);
            case "getItem" -> api.stack(slots.get((int)args[0]));
            case "getContents","getStorageContents" -> contents();
            case "iterator" -> Collections.unmodifiableList(Arrays.asList(contents()))
                    .listIterator(args.length==0 ? 0 : (int)args[0]);
            case "isEmpty" -> slots.stream().noneMatch(data->data.amount()>0);
            case "firstEmpty" -> {
                for (int i=0;i<slots.size();i++) if (slots.get(i).amount()==0) yield i;
                yield -1;
            }
            case "first","all","contains","containsAtLeast" -> search(method.getName(),args);
            default -> throw readOnly();
        };
    }
    private Object search(String name,Object[] args) {
        var matches=new LinkedHashMap<Integer,ItemStack>();
        boolean similar=name.equals("containsAtLeast");
        int count=0;
        for (int i=0;i<slots.size();i++) {
            var data=slots.get(i);
            if (data.amount()<=0) continue;
            var type=api.itemType(data);
            if (type==null) continue; // Occupied, but not a lossless Bukkit match.
            if (args[0] instanceof ItemStack wanted) {
                if (type!=wanted.getType() || !similar && data.amount()!=wanted.getAmount()
                        || !data.tag().equals(api.items.tag(wanted))) continue;
            } else if (type!=args[0]) continue;
            if (name.equals("first")) return i;
            if (name.equals("all")) matches.put(i,api.stack(data));
            count+=args[0] instanceof ItemStack && !similar ? 1 : data.amount();
        }
        if (name.equals("first")) return -1;
        if (name.equals("all")) return matches;
        return count>=(args.length==2 ? (int)args[1] : 1);
    }
}

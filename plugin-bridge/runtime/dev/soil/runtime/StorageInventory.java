package dev.soil.runtime;

import dev.soil.contract.Bridge.Position;
import dev.soil.contract.Bridge.StackData;
import dev.soil.contract.Bridge.Storage;
import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** A detached read-only inventory for the duration of one native event. */
final class StorageInventory implements AutoCloseable {
    final Inventory inventory;
    private final InventoryType type;
    private final Position location;
    private volatile GameApi api;
    private List<StackData> slots;
    private Runnable guard;
    private Supplier<List<Player>> viewers;

    StorageInventory(GameApi api,Storage storage) {
        this(api,InventoryType.valueOf(storage.type().name()),storage.location(),storage.items(),null,
                ()->api.host.storageViewers(storage).stream().distinct().map(api::current).filter(Objects::nonNull).toList());
    }
    StorageInventory(GameApi api,InventoryType type,Position location,List<StackData> slots,
                     Runnable guard,Supplier<List<Player>> viewers) {
        this.api=api;
        this.type=type;
        this.location=location;
        this.slots=slots;
        this.guard=guard;
        this.viewers=viewers;
        inventory=PluginAccess.proxy(Inventory.class,"SoilStorage{"+type+"}",this::read);
    }
    @Override public void close() {
        api=null;
        slots=null;
        guard=null;
        viewers=null;
    }
    private ItemStack[] contents() {
        return slots.stream().map(api::stack).toArray(ItemStack[]::new);
    }
    private Object read(Object target,Method method,Object[] args) {
        var current=api;
        if (current==null) throw new IllegalStateException("Retired native inventory");
        current.owner();
        if (guard!=null) guard.run();
        return switch(method.getName()) {
            case "getType" -> type;
            case "getSize" -> slots.size();
            case "getMaxStackSize" -> 64;
            case "getLocation" -> location==null ? null : api.location(location);
            case "getHolder" -> null;
            case "getViewers" -> viewers.get();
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
            default -> throw new UnsupportedOperationException("The native storage snapshot is read-only");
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

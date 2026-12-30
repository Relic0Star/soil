package dev.soil.runtime;

import dev.soil.contract.Bridge.StackData;
import java.lang.reflect.Method;
import java.util.*;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.*;

/** Transactions validate and encode the whole changed subset before touching Forge slots. */
final class PlayerStorage {
    private static final int STORAGE=36, SIZE=41;
    private final GameApi api;
    private final Player player;
    private final UUID id;
    final PlayerInventory handle;
    private volatile ItemStack[] loginItems;
    void loginSnapshot(boolean enable) {
        api.owner();
        if (!enable) { loginItems=null;return; }
        var items=new ItemStack[SIZE];
        for (int i=0;i<SIZE;i++) {
            var data=api.host.item(id,i);
            // Foreign items stay in Forge. Never write this view back to the server.
            if (data.amount()>0 && !reserved(data)) items[i]=api.stack(data);
        }
        loginItems=items;
    }
    boolean snapshotAccess() {
        return loginItems!=null && api.current(id)==player && api.runtime.authReader();
    }
    private ItemStack[] loginCopy(ItemStack[] items,int start,int count) {
        var result=new ItemStack[count];
        for (int i=0;i<count;i++) {
            var item=items[start+i];
            if (item!=null) result[i]=item.clone();
        }
        return result;
    }
    PlayerStorage(GameApi api,Player player) {
        this.api=api;
        this.player=player;
        this.id=player.getUniqueId();
        handle=PluginAccess.proxy(PlayerInventory.class,"SoilInventory{"+id+"}",this::call);
    }
    private int slot(Object value) {
        if (value instanceof Integer n) return Objects.checkIndex(n,SIZE);
        return switch((EquipmentSlot)value) {
            case HAND -> api.host.selected(id);
            case FEET -> 36;
            case LEGS -> 37;
            case CHEST -> 38;
            case HEAD -> 39;
            case OFF_HAND -> 40;
        };
    }
    private static boolean empty(ItemStack item) {
        return item==null || item.getAmount()<=0 || item.getType().isAir();
    }
    private StackData encode(ItemStack item) {
        if (empty(item)) return StackData.EMPTY;
        if (!item.getType().isItem()) throw new IllegalArgumentException("No item for "+item.getType());
        String tag=api.items.tag(item);
        return new StackData(item.getType().getKey().toString(),item.getAmount(),tag);
    }
    private ItemStack get(int index) {
        return api.stack(api.host.item(id,index));
    }
    private boolean reserved(StackData data) { return data.amount()>0 && api.itemType(data)==null; }
    private void writable(int slot) {
        if (reserved(api.host.item(id,slot)))
            throw new UnsupportedOperationException("Cannot replace native item in slot "+slot);
    }
    private void set(int slot,ItemStack item) {
        writable(slot);
        api.host.items(id,Map.of(slot,encode(item)));
    }
    private ItemStack[] read(int start,int count) {
        var result=new ItemStack[count];
        for(int i=0;i<count;i++) result[i]=get(start+i);
        return result;
    }
    private void write(int start,int count,ItemStack[] items) {
        if (items.length>count) throw new IllegalArgumentException("Too many slots");
        var changes=new LinkedHashMap<Integer,StackData>();
        for(int i=0;i<count;i++) {
            writable(start+i);
            changes.put(start+i,i<items.length ? encode(items[i]) : StackData.EMPTY);
        }
        api.host.items(id,changes);
    }
    private boolean match(ItemStack item,Object wanted,boolean exact) {
        if (empty(item)) return wanted==null || wanted==Material.AIR;
        if (wanted instanceof Material material) return item.getType()==material;
        if (!(wanted instanceof ItemStack other) || item.getType()!=other.getType()) return false;
        return api.items.tag(item).equals(api.items.tag(other)) && (!exact || item.getAmount()==other.getAmount());
    }
    private HashMap<Integer,ItemStack> transfer(ItemStack[] input,boolean adding,int count) {
        // Keep a separate mask. A missing Bukkit representation is never a free slot.
        var storage=new ItemStack[count];
        var occupied=new BitSet(count);
        for(int i=0;i<count;i++) {
            var data=api.host.item(id,i);
            if (reserved(data)) occupied.set(i);
            else storage[i]=api.stack(data);
        }
        var remaining=new HashMap<Integer,ItemStack>();
        var changes=new LinkedHashMap<Integer,StackData>();
        for(int n=0;n<input.length;n++) {
            ItemStack request=Objects.requireNonNull(input[n]);
            if (empty(request)) continue;
            int left=request.getAmount();
            for (int pass=0;pass<(adding?2:1)&&left>0;pass++) {
                for (int i=0;i<count&&left>0;i++) {
                    if (occupied.get(i)) continue;
                    var existing=storage[i];
                    boolean empty=empty(existing);
                    if ((pass==1)!=empty || (!empty && !match(existing,request,false))) continue;
                    int current=empty ? 0 : existing.getAmount();
                    int delta=Math.min(left,adding ? Math.min(64,request.getMaxStackSize())-current : current);
                    if (delta<=0) continue;
                    if (empty) storage[i]=request.clone();
                    storage[i].setAmount(adding ? current+delta : current-delta);
                    left-=delta;
                    changes.put(i,encode(storage[i]));
                }
            }
            if (left>0) {
                var copy=request.clone();
                copy.setAmount(left);
                remaining.put(n,copy);
            }
        }
        if (!changes.isEmpty()) api.host.items(id,changes);
        return remaining;
    }
    private Object call(Object target,Method m,Object[] a) throws Throwable {
        if (!api.host.primary()) {
            var items=loginItems;
            if (items!=null && snapshotAccess()) {
                if (m.getName().equals("getContents")) return loginCopy(items,0,SIZE);
                if (m.getName().equals("getArmorContents")) return loginCopy(items,36,4);
            }
        }
        api.owner();
        if (api.current(id)!=player) throw new IllegalStateException("Retired inventory");
        String name=m.getName();
        switch(name) {
            case "getSize": return SIZE;
            case "getMaxStackSize": return 64;
            case "getHolder": return player;
            case "getLocation": return player.getLocation();
            case "getViewers": return List.of(player);
            case "getType": return InventoryType.PLAYER;
            case "getHeldItemSlot": return api.host.selected(id);
            case "setHeldItemSlot": api.host.selected(id,(int)a[0]);return null;
            case "getItem": return get(slot(a[0]));
            case "setItem": set(slot(a[0]),(ItemStack)a[1]);return null;
            case "getContents": return read(0,SIZE);
            case "getStorageContents": return read(0,STORAGE);
            case "getExtraContents": return read(40,1);
            case "getArmorContents": return read(36,4);
            case "setContents": write(0,SIZE,(ItemStack[])a[0]);return null;
            case "setStorageContents": write(0,STORAGE,(ItemStack[])a[0]);return null;
            case "setExtraContents": write(40,1,(ItemStack[])a[0]);return null;
            case "setArmorContents": write(36,4,(ItemStack[])a[0]);return null;
            case "getItemInHand": case "getItemInMainHand": case "getItemInOffHand": {
                var item=get(name.endsWith("OffHand") ? 40 : api.host.selected(id));
                return item==null ? new ItemStack(Material.AIR) : item;
            }
            case "setItemInHand": case "setItemInMainHand": case "setItemInOffHand":
                set(name.endsWith("OffHand") ? 40 : api.host.selected(id),(ItemStack)a[0]);return null;
            case "getBoots": return get(36);
            case "getLeggings": return get(37);
            case "getChestplate": return get(38);
            case "getHelmet": return get(39);
            case "setBoots": set(36,(ItemStack)a[0]);return null;
            case "setLeggings": set(37,(ItemStack)a[0]);return null;
            case "setChestplate": set(38,(ItemStack)a[0]);return null;
            case "setHelmet": set(39,(ItemStack)a[0]);return null;
            case "addItem": case "removeItem": case "removeItemAnySlot":
                return transfer((ItemStack[])a[0],name.equals("addItem"),name.equals("removeItemAnySlot")?SIZE:STORAGE);
            case "clear":
                if (a.length==0) write(0,SIZE,new ItemStack[0]);
                else set(slot(a[0]),null);
                return null;
            case "isEmpty":
                for(int i=0;i<SIZE;i++) if (api.host.item(id,i).amount()>0) return false;
                return true;
            case "firstEmpty":
                for(int i=0;i<STORAGE;i++) if (api.host.item(id,i).amount()==0) return i;
                return -1;
            case "first": case "all": case "contains": case "containsAtLeast": case "remove": {
                int count=0;
                var matches=new LinkedHashMap<Integer,ItemStack>();
                for(int i=0;i<STORAGE;i++) {
                    var data=api.host.item(id,i);
                    if (reserved(data)) continue;
                    var item=api.stack(data);
                    if (!match(item,a[0],!name.equals("containsAtLeast"))) continue;
                    if (name.equals("first")) return i;
                    if (item==null) continue;
                    count+=a[0] instanceof ItemStack && !name.equals("containsAtLeast") ? 1 : item.getAmount();
                    matches.put(i,item);
                }
                if (name.equals("first")) return -1;
                if (name.equals("all")) return matches;
                if (name.equals("remove")) {
                    var changes=new HashMap<Integer,StackData>();
                    matches.keySet().forEach(index->changes.put(index,StackData.EMPTY));
                    if (!changes.isEmpty()) api.host.items(id,changes);
                    return null;
                }
                return count>=(a.length==2 ? (int)a[1] : 1);
            }
            case "iterator":
                return Collections.unmodifiableList(Arrays.asList(read(0,SIZE))).listIterator(a.length==0 ? 0 : (int)a[0]);
            default: return PluginAccess.fallback(target,m,a);
        }
    }
}

package dev.soil.runtime;

import dev.soil.contract.Bridge.StackData;
import java.util.*;
import java.util.stream.IntStream;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.*;
import org.bukkit.plugin.Plugin;

/** The plugin owns the contents across opens. Only the menu manager publishes slot changes. */
final class MenuInventory implements Inventory {
    final GameApi api;
    final Plugin owner;
    final long cycle;
    final long id;
    final Component title;
    final List<StackData> contents;
    private final InventoryHolder holder;

    MenuInventory(GameApi api,Plugin owner,long id,InventoryHolder holder,int size,Component title) {
        if (size<9 || size>54 || size%9!=0) throw new IllegalArgumentException("Invalid chest size: "+size);
        this.api=api;
        this.owner=owner;
        cycle=api.runtime.menuCycle(owner);
        this.id=id;
        this.holder=holder;
        this.title=Objects.requireNonNull(title);
        contents=Arrays.asList(new StackData[size]);
        Collections.fill(contents,StackData.EMPTY);
    }

    private void check() { api.menus.check(this); }
    @Override public int getSize() { check();return contents.size(); }
    @Override public InventoryType getType() { check();return InventoryType.CHEST; }
    @Override public InventoryHolder getHolder() { check();return holder; }
    @Override public InventoryHolder getHolder(boolean snapshot) { return getHolder(); }
    @Override public Location getLocation() { check();return null; }
    @Override public List<HumanEntity> getViewers() { check();return List.copyOf(api.menus.viewers(this)); }
    @Override public int close() { check();return api.menus.closeAll(this); }
    @Override public int getMaxStackSize() { check();return 64; }
    @Override public void setMaxStackSize(int size) {
        check();
        if (size!=64) throw new UnsupportedOperationException("Native chest menus have a fixed stack limit");
    }

    @Override public ItemStack getItem(int slot) {
        check();
        return api.stack(contents.get(slot));
    }
    @Override public ItemStack[] getContents() {
        check();
        return contents.stream().map(api::stack).toArray(ItemStack[]::new);
    }
    @Override public ItemStack[] getStorageContents() { return getContents(); }
    private void writable(int slot) {
        var current=contents.get(slot);
        if (current.amount()>0 && api.itemType(current)==null)
            throw new UnsupportedOperationException("Cannot replace native item in slot "+slot);
    }
    private void unchanged(int slot,StackData before) {
        if (!contents.get(slot).equals(before)) throw new IllegalStateException("Menu slot changed during write: "+slot);
    }
    private void commit(List<StackData> before,Map<Integer,StackData> changes) {
        if (changes.isEmpty()) return;
        // An item getter can trigger a native edit whose notification is still deferred.
        check();
        for (int slot:changes.keySet()) unchanged(slot,before.get(slot));
        api.menus.write(this,changes);
    }
    private StackData encodeSlot(ItemStack item) {
        var data=api.encode(item);
        if (data.amount()==0) return StackData.EMPTY;
        var type=api.itemType(data);
        if (type==null) throw new IllegalArgumentException("Unsupported menu item: "+data.key());
        if (data.amount()>Math.min(64,type.getMaxStackSize()))
            throw new IllegalArgumentException("Oversized menu stack: "+data.key());
        return data;
    }
    @Override public void setItem(int slot,ItemStack item) {
        check();
        writable(slot);
        var before=contents.get(slot);
        var value=encodeSlot(item);
        check();
        unchanged(slot,before);
        api.menus.write(this,Map.of(slot,value));
    }
    @Override public void setContents(ItemStack[] items) {
        check();
        if (items.length>contents.size()) throw new IllegalArgumentException("Too many slots");
        var before=List.copyOf(contents);
        var changes=new LinkedHashMap<Integer,StackData>();
        for (int i=0;i<contents.size();i++) {
            writable(i);
            changes.put(i,i<items.length ? encodeSlot(items[i]) : StackData.EMPTY);
        }
        commit(before,changes);
    }
    @Override public void setStorageContents(ItemStack[] items) { setContents(items); }
    @Override public void clear(int slot) { setItem(slot,null); }
    @Override public void clear() { setContents(new ItemStack[0]); }

    @Override public int firstEmpty() {
        check();
        for (int i=0;i<contents.size();i++) if (contents.get(i).amount()==0) return i;
        return -1;
    }
    @Override public boolean isEmpty() {
        check();
        return contents.stream().noneMatch(data->data.amount()>0);
    }
    private static boolean similar(StackData data,StackData wanted) {
        return data.amount()>0 && !data.nativeOnly() && data.key().equals(wanted.key()) && data.tag().equals(wanted.tag());
    }
    private IntStream slots(Material material) {
        check();
        if (material==null) throw new IllegalArgumentException("Missing material");
        return IntStream.range(0,contents.size()).filter(i->api.itemType(contents.get(i))==material);
    }
    private IntStream slots(ItemStack item,boolean exact) {
        check();
        if (item==null || item.getAmount()<=0 || item.getType().isAir()) return IntStream.empty();
        var wanted=api.encode(item);
        check();
        return IntStream.range(0,contents.size()).filter(i->{
            var data=contents.get(i);
            return exact ? data.equals(wanted) : similar(data,wanted);
        });
    }
    @Override public int first(Material material) { return slots(material).findFirst().orElse(-1); }
    @Override public int first(ItemStack item) { return slots(item,true).findFirst().orElse(-1); }
    @Override public boolean contains(Material material) { return first(material)>=0; }
    @Override public boolean contains(ItemStack item) { return first(item)>=0; }
    @Override public boolean contains(Material material,int amount) {
        return slots(material).map(i->contents.get(i).amount()).sum()>=amount;
    }
    @Override public boolean contains(ItemStack item,int amount) { return slots(item,true).count()>=amount; }
    @Override public boolean containsAtLeast(ItemStack item,int amount) {
        return slots(item,false).map(i->contents.get(i).amount()).sum()>=amount;
    }
    private HashMap<Integer,ItemStack> matches(IntStream slots) {
        var result=new LinkedHashMap<Integer,ItemStack>();
        slots.forEach(i->result.put(i,api.stack(contents.get(i))));
        return result;
    }
    @Override public HashMap<Integer,ItemStack> all(Material material) { return matches(slots(material)); }
    @Override public HashMap<Integer,ItemStack> all(ItemStack item) { return matches(slots(item,true)); }
    private void erase(IntStream slots) {
        var changes=new LinkedHashMap<Integer,StackData>();
        slots.forEach(i->changes.put(i,StackData.EMPTY));
        if (!changes.isEmpty()) api.menus.write(this,changes);
    }
    @Override public void remove(Material material) { erase(slots(material)); }
    @Override public void remove(ItemStack item) { erase(slots(item,true)); }

    @Override public HashMap<Integer,ItemStack> addItem(ItemStack... items) { return transfer(items,true); }
    @Override public HashMap<Integer,ItemStack> removeItem(ItemStack... items) { return transfer(items,false); }
    @Override public HashMap<Integer,ItemStack> removeItemAnySlot(ItemStack... items) { return removeItem(items); }
    private HashMap<Integer,ItemStack> transfer(ItemStack[] items,boolean adding) {
        check();
        var before=List.copyOf(contents);
        var changes=new LinkedHashMap<Integer,StackData>();
        var remaining=new LinkedHashMap<Integer,ItemStack>();
        for (int n=0;n<items.length;n++) {
            var item=items[n];
            if (item==null) throw new IllegalArgumentException("Missing item at index "+n);
            int left=item.getAmount();
            if (left<=0 || item.getType().isAir()) continue;
            // A request can span several stacks. Encode just one item to validate its type and tag.
            var one=item.clone();
            one.setAmount(1);
            var wanted=encodeSlot(one);
            int limit=Math.min(64,one.getType().getMaxStackSize());
            for (int pass=0;pass<(adding ? 2 : 1) && left>0;pass++) {
                for (int i=0;i<contents.size() && left>0;i++) {
                    var data=changes.getOrDefault(i,before.get(i));
                    int count=data.amount();
                    if (pass==0 ? !similar(data,wanted) : count!=0) continue;
                    int delta=Math.min(left,adding ? limit-count : count);
                    if (delta<=0) continue;
                    int next=adding ? count+delta : count-delta;
                    changes.put(i,next==0 ? StackData.EMPTY : new StackData(wanted.key(),next,wanted.tag()));
                    left-=delta;
                }
            }
            if (left>0) {
                var copy=item.clone();
                copy.setAmount(left);
                remaining.put(n,copy);
            }
        }
        commit(before,changes);
        return remaining;
    }

    @Override public ListIterator<ItemStack> iterator() { return iterator(0); }
    @Override public ListIterator<ItemStack> iterator(int index) {
        check();
        return new AbstractList<ItemStack>() {
            @Override public int size() { return getSize(); }
            @Override public ItemStack get(int i) { return getItem(i); }
            @Override public ItemStack set(int i,ItemStack item) {
                var old=getItem(i);
                setItem(i,item);
                return old;
            }
        }.listIterator(index<0 ? contents.size()+1+index : index);
    }
}

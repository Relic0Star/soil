package dev.soil.forge;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.StackData;
import java.util.*;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.slf4j.LoggerFactory;

/** One native container per viewed plugin inventory, one vanilla menu and cursor per viewer. */
final class ForgeMenus {
    private final ForgeHost host;
    Bridge bridge;
    private final Map<UUID,PluginMenu> sessions=new HashMap<>();
    private final Map<Long,Top> inventories=new HashMap<>();
    private final Set<UUID> opening=new HashSet<>();

    ForgeMenus(ForgeHost host) { this.host=host; }

    private final class Top extends SimpleContainer {
        final long inventory;
        final Set<PluginMenu> viewers=new HashSet<>();
        boolean dirty;
        private int depth;
        private boolean notify;
        Top(long inventory,ItemStack[] contents) {
            super(contents);
            this.inventory=inventory;
        }
        // SimpleContainer normally calls listeners after every slot write. A listener
        // must not see a half-finished drag and return its still-undebited cursor.
        void begin() { depth++; }
        private StackData checkItem(ItemStack item) {
            // Forge hooks can write even while vanilla is in the middle of
            // a click. Deferring notifications never grants native admission.
            owner();
            var data=transferable(item);
            if (data.nativeOnly())
                throw new UnsupportedOperationException("Cannot put a native-only stack in a plugin menu");
            return data;
        }
        @Override public void setItem(int slot,ItemStack item) {
            checkItem(item);
            super.setItem(slot,item);
        }
        private void applyChecked(Map<Integer,ItemStack> items) {
            items.forEach(super::setItem);
        }
        @Override public ItemStack removeItemNoUpdate(int slot) {
            owner();
            var removed=super.removeItemNoUpdate(slot);
            // Refresh the Bukkit snapshot on its next read without firing native listeners here.
            if (!removed.isEmpty()) dirty=true;
            return removed;
        }
        @Override public void setChanged() {
            owner();
            dirty=true;
            notify=true;
            if (depth==0) flush();
        }
        void end() {
            if (--depth==0 && notify) flush();
        }
        private void flush() {
            // A menu slot listener can write another slot inside broadcastChanges.
            // Publish that final change too, without recursively broadcasting it.
            depth++;
            try {
                publishNative(this);
                broadcast(this);
            } finally {
                try { publishNative(this); }
                finally {
                    depth--;
                    notify=false;
                    super.setChanged();
                }
            }
        }
    }

    static final class PluginMenu extends ChestMenu {
        final long token;
        final MenuDragPlan drag=new MenuDragPlan();
        private final ServerPlayer player;
        private final Top top;
        private long revision;
        private boolean removed;
        private java.util.function.Predicate<Slot> pickup;

        private PluginMenu(int id,Inventory bottom,ServerPlayer player,long token,Top top) {
            super(type(top.getContainerSize()),id,bottom,top,top.getContainerSize()/9);
            this.token=token;
            this.player=player;
            this.top=top;
        }

        // In Forge 47.4.32, ItemStackedOnOtherEvent fires inside doClick,
        // after the Bukkit decision but before vanilla asks the slot for
        // permission. Recheck at that boundary only for our own chest menus.
        @Override protected Slot addSlot(Slot slot) {
            if (slot.getClass()!=Slot.class) throw new UnsupportedOperationException("Custom native chest slot");
            return super.addSlot(new Slot(slot.container,slot.getContainerSlot(),slot.x,slot.y) {
                @Override public boolean mayPickup(Player who) {
                    return (pickup==null || pickup.test(this)) && super.mayPickup(who);
                }
                @Override public boolean mayPlace(ItemStack item) {
                    return (pickup==null || pickup.test(this)) && super.mayPlace(item);
                }
                @Override public ItemStack safeInsert(ItemStack item,int count) {
                    // A hook can replace the cursor even when the target is
                    // empty. Returning the stale argument would undo that edit.
                    if (pickup!=null && !pickup.test(this)) return getCarried();
                    return super.safeInsert(item,count);
                }
            });
        }

        @Override public void removed(Player player) {
            if (removed) return;
            removed=true;
            drag.reset();
            // Vanilla alone returns or drops the cursor before Forge posts Close.
            super.removed(player);
        }
    }

    private static MenuType<?> type(int size) {
        return switch (size) {
            case 9 -> MenuType.GENERIC_9x1;
            case 18 -> MenuType.GENERIC_9x2;
            case 27 -> MenuType.GENERIC_9x3;
            case 36 -> MenuType.GENERIC_9x4;
            case 45 -> MenuType.GENERIC_9x5;
            case 54 -> MenuType.GENERIC_9x6;
            default -> throw new IllegalArgumentException("Invalid chest size "+size);
        };
    }

    private void owner() {
        if (!host.primary()) throw new IllegalStateException("Off-thread access to a plugin menu");
    }

    private boolean online(ServerPlayer p) {
        return p!=null && host.find(p.getUUID())==p && p.connection!=null && p.connection.player==p &&
                p.connection.isAcceptingMessages() && p.isAlive() && bridge!=null && !bridge.locked(p.getUUID());
    }

    private ItemStack stack(StackData data) {
        var item=host.stack(data);
        if (data.amount()<0 || item.getCount()!=data.amount() || data.amount()>64)
            throw new IllegalArgumentException("Invalid plugin menu stack "+data.key());
        return item;
    }

    // The final viewer may close at any time. Never move a stack into a detached
    // inventory unless a later open can reconstruct its count, item and entire tag.
    StackData transferable(ItemStack stack) {
        var data=host.stackData(stack);
        if (data.nativeOnly() || stack.isEmpty()) return data;
        if (data.amount()<=Math.min(64,stack.getMaxStackSize())) {
            try {
                // Copies can inherit an older capability dispatcher. A new
                // stack of the same count must also be safe after reopening.
                if (Objects.equals(host.stack(data).getTag(),stack.getTag())) return data;
            } catch (IllegalArgumentException | UnsupportedOperationException ignored) {
                // Keep the original stack on the native side.
            }
        }
        return new StackData(data.key(),data.amount(),"",true);
    }

    boolean openMenu(UUID id,long token,long inventory,String titleJson,List<StackData> contents) {
        owner();
        var p=host.find(id);
        // Forge still points at the removed menu throughout the Close event.
        if (!online(p) || (p.containerMenu instanceof PluginMenu old && old.removed) || !opening.add(id)) return false;
        try {
            var previous=p.containerMenu;
            type(contents.size());
            var title=Objects.requireNonNull(Component.Serializer.fromJson(titleJson),"Missing menu title");
            var ready=contents.stream().map(this::stack).toArray(ItemStack[]::new);
            var existing=inventories.get(inventory);
            if (existing!=null && existing.getContainerSize()!=ready.length)
                throw new IllegalArgumentException("Shared menu size changed");
            // Closing can run arbitrary plugin code. Recheck identity before allocating a new window.
            if (!online(p) || p.containerMenu!=previous) return false;
            if (previous!=p.inventoryMenu) p.closeContainer();
            if (!online(p) || p.containerMenu!=p.inventoryMenu) return false;
            var latest=previous==p.inventoryMenu ? contents : bridge.menuInitial(id,token,contents);
            if (latest==null || latest.size()!=ready.length) return false;
            var initial=latest==contents ? ready : latest.stream().map(this::stack).toArray(ItemStack[]::new);
            if (!online(p) || p.containerMenu!=p.inventoryMenu) return false;
            var stale=sessions.get(id);
            if (stale!=null) detach(stale);
            var top=inventories.computeIfAbsent(inventory,key->new Top(key,initial));
            PluginMenu[] created=new PluginMenu[1];
            boolean accepted=false;
            try {
                var result=p.openMenu(new SimpleMenuProvider((window,bottom,viewer)->{
                    var menu=new PluginMenu(window,bottom,p,token,top);
                    // Forge posts Open inside p.openMenu and may also close the
                    // new menu there. Establish ownership before that dispatch.
                    top.viewers.add(menu);
                    sessions.put(id,menu);
                    return created[0]=menu;
                },title));
                var menu=created[0];
                if (menu==null || !active(p,menu) ||
                        result.isEmpty() || result.getAsInt()!=menu.containerId) return false;
                // Some hooks use removeItemNoUpdate or change a stack in place.
                // Reconcile once even when no container notification was emitted.
                bridge.menuChanged(id,token,snapshot(top));
                if (!active(p,menu)) return false;
                accepted=true;
                return true;
            } finally {
                if (!accepted) {
                    var menu=created[0];
                    try {
                        if (menu!=null && !menu.removed && p.containerMenu==menu && host.find(id)==p) p.closeContainer();
                    } finally {
                        if (menu!=null && detach(menu) && bridge!=null) bridge.menuClosed(id,token,snapshot(top));
                        if (top.viewers.isEmpty()) inventories.remove(inventory,top);
                    }
                }
            }
        } finally { opening.remove(id); }
    }

    boolean active(ServerPlayer player,PluginMenu menu) {
        owner();
        return menu!=null && menu.player==player && !menu.removed && player.containerMenu==menu &&
                sessions.get(player.getUUID())==menu && online(player);
    }

    boolean menuActive(UUID id,long token) {
        owner();
        var menu=sessions.get(id);
        return menu!=null && menu.token==token && active(menu.player,menu);
    }

    boolean menuClosing(UUID id,long token) {
        owner();
        var menu=sessions.get(id);
        return menu!=null && menu.token==token && menu.removed && menu.player.containerMenu==menu;
    }

    long revision(ServerPlayer player,PluginMenu menu) {
        return active(player,menu) ? menu.revision : -1L;
    }

    private PluginMenu require(UUID id,long token) {
        if (!menuActive(id,token)) throw new IllegalStateException("Inactive plugin menu");
        return sessions.get(id);
    }

    private void broadcast(Top top) {
        for (var menu:List.copyOf(top.viewers))
            if (active(menu.player,menu)) menu.broadcastChanges();
    }

    private void checkTargets(Top top,List<StackData> expected,Set<Integer> slots) {
        if (expected.size()!=top.getContainerSize()) throw new IllegalArgumentException("Invalid menu snapshot");
        for (int slot:slots) {
            Objects.checkIndex(slot,expected.size());
            var current=host.stackData(top.getItem(slot));
            if (!current.equals(expected.get(slot))) {
                top.dirty=true;
                throw new IllegalStateException("Plugin menu slot changed during write: "+slot);
            }
            if (current.nativeOnly())
                throw new UnsupportedOperationException("Cannot overwrite native menu slot "+slot);
        }
    }

    void menuItems(UUID id,long token,List<StackData> expected,Map<Integer,StackData> changes,Runnable publish) {
        var menu=require(id,token);
        if (changes.isEmpty()) { publish.run();return; }
        var top=menu.top;
        long before=menu.revision;
        boolean pending=top.dirty;
        // An in-place native split can bypass both setChanged and the revision counter.
        if (expected==null) expected=snapshot(top);
        checkTargets(top,expected,changes.keySet());
        var ready=new LinkedHashMap<Integer,ItemStack>();
        boolean normalized=false;
        for (var entry:changes.entrySet()) {
            var item=stack(entry.getValue());
            // Capability reconstruction can reject a later slot or reenter this menu.
            if (!top.checkItem(item).equals(entry.getValue())) normalized=true;
            ready.put(entry.getKey(),item);
        }
        checkTargets(top,expected,changes.keySet());
        if (revision(menu.player,menu)!=before || top.dirty!=pending)
            throw new IllegalStateException("Plugin menu changed during write");
        // A write through any viewer invalidates pending clicks and drags on every shared view.
        for (var viewer:top.viewers) viewer.revision++;
        top.begin();
        try {
            top.applyChecked(ready);
            // Native defaults such as Damage:0 must be visible to the next slot comparison.
            top.dirty=pending || normalized;
            publish.run();
        } finally { top.end(); }
    }

    StackData menuCursor(UUID id,long token) {
        return host.stackData(require(id,token).getCarried());
    }

    void menuCursor(UUID id,long token,StackData data) {
        var menu=require(id,token);
        long before=menu.revision;
        var carried=host.stackData(menu.getCarried());
        if (carried.nativeOnly())
            throw new UnsupportedOperationException("Cannot overwrite native menu cursor");
        var ready=stack(data);
        if (revision(menu.player,menu)!=before || !carried.equals(host.stackData(menu.getCarried())))
            throw new IllegalStateException("Plugin menu cursor changed during write");
        menu.revision++;
        menu.setCarried(ready);
        menu.broadcastChanges();
    }

    private List<StackData> snapshot(Top top) {
        var items=new ArrayList<StackData>(top.getContainerSize());
        for (int i=0;i<top.getContainerSize();i++) items.add(host.stackData(top.getItem(i)));
        return List.copyOf(items);
    }

    void refreshMenu(long inventory) {
        owner();
        var top=inventories.get(inventory);
        if (top==null || bridge==null) return;
        if (top.dirty) publishNative(top);
        // Forge Open can observe native defaults before openMenu returns. Close
        // can still see silent removals before the last viewer is detached.
        for (var menu:top.viewers) {
            if (!menu.removed && opening.isEmpty()) continue;
            var player=menu.player;
            if (player.containerMenu!=menu) continue;
            var id=player.getUUID();
            if (menu.removed ? host.find(id)==player : opening.contains(id) && active(player,menu)) {
                bridge.menuChanged(id,menu.token,snapshot(top));
                return;
            }
        }
    }

    private void publishNative(Top top) {
        if (!top.dirty) return;
        // The actor may have closed inside a Forge hook. Remaining viewers
        // still need both the new slots and invalidation of their old drags.
        for (var menu:top.viewers) if (active(menu.player,menu)) {
            top.dirty=false;
            for (var viewer:top.viewers) viewer.revision++;
            bridge.menuChanged(menu.player.getUUID(),menu.token,snapshot(top));
            return;
        }
    }

    void click(ServerPlayer player,PluginMenu menu,int raw,int button,ClickType action,StackData current,StackData cursor) {
        if (raw==AbstractContainerMenu.SLOT_CLICKED_OUTSIDE && action==ClickType.PICKUP &&
                button==0 && !menu.getCarried().isEmpty()) {
            // Vanilla clears a whole-stack cursor after drop(). A Forge toss
            // listener can close now and return that same stack a second time.
            var stack=menu.getCarried();
            menu.setCarried(ItemStack.EMPTY);
            player.drop(stack,true);
            return;
        }
        if (action==ClickType.PICKUP && raw>=0) {
            var target=menu.getSlot(raw);
            var source=target.getItem();
            var carried=menu.getCarried();
            long before=menu.revision;
            int inventoryVersion=player.getInventory().getTimesChanged();
            menu.pickup=slot->slot!=target || revision(player,menu)==before &&
                    player.getInventory().getTimesChanged()==inventoryVersion &&
                    source==slot.getItem() && carried==menu.getCarried() &&
                    current.equals(host.stackData(source)) && cursor.equals(host.stackData(carried));
        }
        menu.top.begin();
        try { menu.clicked(raw,button,action,player); }
        finally {
            menu.pickup=null;
            menu.top.end();
        }
    }

    boolean applyDrag(ServerPlayer player,PluginMenu menu,Map<Slot,ItemStack> writes,ItemStack remainder) {
        if (!active(player,menu)) return false;
        var previous=new LinkedHashMap<Slot,ItemStack>();
        for (var slot:writes.keySet()) previous.put(slot,slot.getItem());
        var cursor=menu.getCarried();
        menu.top.begin();
        try {
            try {
                menu.setCarried(remainder);
                writes.forEach(Slot::setByPlayer);
            } catch (RuntimeException | Error failure) {
                previous.forEach(Slot::setByPlayer);
                menu.setCarried(cursor);
                throw failure;
            }
            return true;
        } finally { menu.top.end(); }
    }

    private boolean detach(PluginMenu menu) {
        if (!sessions.remove(menu.player.getUUID(),menu)) return false;
        var top=menu.top;
        top.viewers.remove(menu);
        if (top.viewers.isEmpty()) inventories.remove(top.inventory,top);
        return true;
    }

    void closed(ServerPlayer p,AbstractContainerMenu container) {
        owner();
        if (!(container instanceof PluginMenu menu) || menu.player!=p || !detach(menu)) return;
        // Never let a late close from a retired player target a replacement session.
        if (bridge!=null && (opening.contains(p.getUUID()) || p.containerMenu==menu && host.find(p.getUUID())==p)) {
            // A callback failure must not abort the native reset to inventoryMenu.
            try { bridge.menuClosed(p.getUUID(),menu.token,snapshot(menu.top)); }
            catch (RuntimeException | LinkageError failure) {
                LoggerFactory.getLogger("SoilPlugins").warn("Cannot dispatch plugin menu close",failure);
            }
        }
    }

    void closeMenu(UUID id,long token) {
        owner();
        var menu=sessions.get(id);
        if (menu==null || menu.token!=token) return;
        var p=menu.player;
        if (p.containerMenu!=menu || host.find(id)!=p) { detach(menu);return; }
        // Only explicit cleanup (including hot disable) asks us to settle
        // an already removed menu. The later Forge notification is idempotent.
        if (menu.removed) { closed(p,menu);return; }
        try { p.closeContainer(); }
        finally {
            // Shutdown may already have stopped forwarding Forge events.
            if (menu.removed || p.containerMenu!=menu) detach(menu);
        }
    }

    void clear() {
        owner();
        bridge=null;
        for (var menu:List.copyOf(sessions.values())) {
            try { closeMenu(menu.player.getUUID(),menu.token); }
            catch (RuntimeException | LinkageError failure) {
                LoggerFactory.getLogger("SoilPlugins").warn("Cannot close plugin menu",failure);
            }
        }
        sessions.clear();
        inventories.clear();
    }
}

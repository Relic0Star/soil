package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.Plugin;

/** One server-thread session per player. Inventory identity survives a close, window identity never does. */
final class Menus {
    private final GameApi api;
    private final Map<UUID,View> active=new HashMap<>();
    private final Map<UUID,View> opening=new HashMap<>();
    private final Set<Player> leaving=Collections.newSetFromMap(new IdentityHashMap<>());
    private long sequence;

    Menus(GameApi api) { this.api=api; }

    record Binding(UUID player,long token) {}

    Binding bind(UUID id,Plugin plugin) {
        api.owner();
        var view=active.get(id);
        if (view==null || view.top.owner!=plugin || !live(view)) return null;
        if (view.binding==null) view.binding=new Binding(id,view.token);
        return view.binding;
    }

    boolean current(Binding binding) {
        api.owner();
        var view=active.get(binding.player());
        return view!=null && view.binding==binding && live(view);
    }

    MenuInventory create(Object[] args) {
        api.owner();
        var plugin=PluginHelp.currentPlugin();
        if (api.runtime.menuCycle(plugin)<0) throw new IllegalStateException("No active plugin for inventory");
        int size;
        if (args[1] instanceof Integer n) size=n;
        else if (args[1]==InventoryType.CHEST) size=27;
        else throw new UnsupportedOperationException("Only chest inventories are available");
        var title=args.length==3 ? Messages.component(args[2]) : Component.text("Chest");
        return new MenuInventory(api,plugin,++sequence,(InventoryHolder)args[0],size,title);
    }

    void check(MenuInventory top) {
        api.owner();
        if (top.api!=api || !api.runtime.readableMenu(top.owner,top.cycle))
            throw new IllegalStateException("Inactive plugin inventory");
        api.host.refreshMenu(top.id);
    }

    private boolean accessible(View view) {
        return !view.retired && api.current(view.id)==view.player && (view.closing || !leaving.contains(view.player)) &&
                api.runtime.readableMenu(view.top.owner,view.top.cycle) &&
                !api.runtime.locked(view.id);
    }

    private boolean available(View view) {
        return accessible(view) && (view.closing || view.top.cycle==api.runtime.menuCycle(view.top.owner));
    }

    private boolean attached(View view) {
        return view!=null && !view.closing && active.get(view.id)==view && accessible(view) &&
                api.host.menuActive(view.id,view.token);
    }

    private boolean live(View view) {
        return attached(view) && view.top.cycle==api.runtime.menuCycle(view.top.owner);
    }

    InventoryView view(Player player) {
        api.owner();
        UUID id=player.getUniqueId();
        var next=opening.get(id);
        if (next!=null && next.openEvent && next.player==player) return available(next) ? next : null;
        var view=active.get(id);
        return view!=null && view.player==player && (view.closing ? available(view) : live(view)) ? view : null;
    }

    InventoryView open(Player player,MenuInventory top) {
        check(top);
        if (top.cycle!=api.runtime.menuCycle(top.owner)) return null;
        UUID id=player.getUniqueId();
        var old=active.get(id);
        if (api.current(id)!=player || leaving.contains(player) || api.runtime.locked(id) || api.runtime.nativeChest(player)!=null ||
                old!=null && old.closing || opening.containsKey(id)) return null;
        var next=new View(player,top,++sequence);
        opening.put(id,next);
        boolean opened=false,accepted=false;
        try {
            var event=new InventoryOpenEvent(next);
            next.openEvent=true;
            try {
                if (!api.runtime.forward(event,()->available(next)) || event.isCancelled() || !available(next)) return null;
            } finally { next.openEvent=false; }
            // A close listener can edit the inventory we are about to open.
            if (old!=null && active.get(id)==old) close(old);
            if (!available(next) || active.containsKey(id)) return null;
            next.openBase=new ArrayList<>(top.contents);
            opened=api.host.openMenu(id,next.token,top.id,Messages.json(top.title),List.copyOf(next.openBase));
            if (!opened || !available(next) || !api.host.menuActive(id,next.token)) return null;
            // A native chest's close event or a Forge open callback may have edited a detached top.
            var initial=next.openBase;
            if (!initial.equals(top.contents)) {
                var edits=new LinkedHashMap<Integer,StackData>();
                for (int i=0;i<initial.size();i++) if (!initial.get(i).equals(top.contents.get(i)))
                    edits.put(i,top.contents.get(i));
                api.host.menuItems(id,next.token,List.copyOf(initial),edits,()->edits.forEach(initial::set));
                if (!available(next) || !api.host.menuActive(id,next.token)) return null;
            }
            if (next.stagedCursor.amount()>0) {
                if (api.host.menuCursor(id,next.token).amount()!=0) return null;
                api.host.menuCursor(id,next.token,next.stagedCursor);
            }
            if (!available(next) || !api.host.menuActive(id,next.token)) return null;
            next.pending=false;
            active.put(id,next);
            accepted=true;
            return next;
        } finally {
            try {
                if (!accepted) {
                    next.retired=true;
                    if (opened) api.host.closeMenu(id,next.token);
                }
            } finally { next.openBase=null;opening.remove(id,next); }
        }
    }

    List<StackData> initial(UUID id,long token,List<StackData> beforeClose) {
        api.owner();
        var next=opening.get(id);
        if (next==null || next.token!=token || next.openBase==null || !available(next)) return null;
        if (beforeClose.equals(next.top.contents)) return beforeClose;
        // Forge has finished the previous chest's close callbacks. The new
        // container must start with their edits before another viewer can join.
        Collections.copy(next.openBase,next.top.contents);
        return List.copyOf(next.openBase);
    }

    boolean close(Player player) {
        api.owner();
        var view=active.get(player.getUniqueId());
        var pending=opening.get(player.getUniqueId());
        if (pending!=null && pending.player==player && (view==null || !view.closing)) {
            pending.retired=true;
            return true;
        }
        if (view==null || view.player!=player) return false;
        close(view);
        return true;
    }

    private void close(View view) {
        // A higher-priority Forge Close listener can ask Bukkit to close again.
        // Leave the token in place for the original final snapshot at LOWEST.
        if (view.retired || view.closing || api.host.menuClosing(view.id,view.token)) return;
        try { api.host.closeMenu(view.id,view.token); }
        finally { discard(view); }
    }

    private void discard(View view) {
        if (view.retired) return;
        view.retired=true;
        active.remove(view.id,view);
        unbind(view);
    }

    private void unbind(View view) {
        var binding=view.binding;
        view.binding=null;
        if (binding!=null) api.runtime.bus.cancelMenu(binding);
    }

    void closed(UUID id,long token,List<StackData> finalSlots) {
        api.owner();
        var view=active.get(id);
        if (view==null) {
            var next=opening.get(id);
            if (next!=null && next.token==token && next.openBase!=null) {
                // A Forge Open hook can take an item and close before the
                // plugin receives a view. Settle without inventing a close event.
                settleOpening(next,finalSlots);
                next.openBase=null;
                next.retired=true;
            }
            return;
        }
        if (view.token!=token || view.closing) return;
        view.closing=true;
        try {
            // Forge can close the menu inside a drop hook, before the click returns.
            if (finalSlots.size()!=view.top.contents.size()) throw new IllegalArgumentException("Invalid closing menu snapshot");
            publish(view.top,finalSlots);
            if (available(view) && api.runtime.interestedInChestClose())
                api.runtime.forward(new InventoryCloseEvent(view));
        } finally { discard(view); }
    }

    void leaving(Player player) { api.owner();leaving.add(player); }
    void left(Player player) { api.owner();leaving.remove(player); }
    void retire(UUID id) {
        api.owner();
        var pending=opening.get(id);
        if (pending!=null) pending.retired=true;
        var view=active.get(id);
        if (view!=null) close(view);
    }

    void disable(Plugin plugin) {
        api.owner();
        var windows=active.values().stream().filter(v->v.top.owner==plugin).toList();
        for (var view:windows) unbind(view);
        for (var view:List.copyOf(opening.values())) if (view.top.owner==plugin) {
            view.retired=true;
            // A native Open listener may already have taken an item. Settle
            // its final snapshot before onDisable saves the shared inventory.
            try {
                if (view.openBase!=null && (api.host.menuActive(view.id,view.token) ||
                        api.host.menuClosing(view.id,view.token)))
                    api.host.closeMenu(view.id,view.token);
            } catch (Throwable t) { PluginAccess.error(plugin.getName()+" opening menu cleanup",t); }
        }
        for (var view:windows) {
            try {
                // A HIGH Forge Close hook can stop the plugin before our LOWEST
                // callback. Settle exactly once before onDisable saves the top.
                if (!view.retired && !view.closing && api.host.menuClosing(view.id,view.token))
                    api.host.closeMenu(view.id,view.token);
                else close(view);
            }
            catch (Throwable t) { PluginAccess.error(plugin.getName()+" menu cleanup",t); }
        }
    }

    List<HumanEntity> viewers(MenuInventory top) {
        check(top);
        var players=new ArrayList<HumanEntity>();
        for (var view:active.values()) if (view.top==top && (view.closing ? available(view) : attached(view))) players.add(view.player);
        return players;
    }

    int closeAll(MenuInventory top) {
        check(top);
        int count=0;
        for (var view:List.copyOf(active.values()))
            if (view.top==top && live(view)) { close(view);count++; }
        return count;
    }

    void write(MenuInventory top,Map<Integer,StackData> changes) {
        check(top);
        // A single native top backs every viewer. Validate and apply there before publishing to Bukkit.
        for (var view:active.values()) if (view.top==top && attached(view)) {
            api.host.menuItems(view.id,view.token,List.copyOf(top.contents),changes,()->publish(top,changes));
            return;
        }
        // During Forge Open the native window is already usable. A write reentering
        // through a container listener must reach it before the listener returns.
        for (var next:opening.values()) if (next.top==top && next.openBase!=null &&
                accessible(next) && api.host.menuActive(next.id,next.token)) {
            api.host.menuItems(next.id,next.token,List.copyOf(next.openBase),changes,()->publish(top,changes));
            return;
        }
        // A removed window can still own the final native snapshot. A write
        // to the detached cache would be overwritten when Forge posts Close.
        for (var view:active.values()) if (view.top==top && api.host.menuClosing(view.id,view.token))
            throw new IllegalStateException("Plugin menu is awaiting native close");
        for (var next:opening.values()) if (next.top==top && api.host.menuClosing(next.id,next.token))
            throw new IllegalStateException("Opening menu is awaiting native close");
        changes.forEach(top.contents::set);
    }

    // Every attached opening uses the same native container. If another
    // viewer publishes a write and Forge undoes it during Open, compare the
    // final slots to that write, not to the older, pre-open contents.
    private void publish(MenuInventory top,Map<Integer,StackData> edits) {
        edits.forEach(top.contents::set);
        for (var next:opening.values()) if (next.top==top && next.openBase!=null &&
                api.host.menuActive(next.id,next.token)) edits.forEach(next.openBase::set);
    }

    private void publish(MenuInventory top,List<StackData> slots) {
        Collections.copy(top.contents,slots);
        for (var next:opening.values()) if (next.top==top && next.openBase!=null &&
                api.host.menuActive(next.id,next.token)) Collections.copy(next.openBase,slots);
    }

    private void settleOpening(View next,List<StackData> slots) {
        if (slots.size()!=next.openBase.size()) throw new IllegalArgumentException("Invalid opening menu snapshot");
        // Keep independent plugin edits made while closing the previous native chest.
        // An inner Open can take and close before the outer Open returns. Its
        // final changes are also the baseline for every other attached opening.
        Map<Integer,StackData> edits=null;
        for (int i=0;i<slots.size();i++) if (!slots.get(i).equals(next.openBase.get(i))) {
            if (edits==null) edits=new LinkedHashMap<>();
            edits.put(i,slots.get(i));
        }
        if (edits!=null) publish(next.top,edits);
    }

    void changed(UUID id,long token,List<StackData> slots) {
        api.owner();
        var view=active.get(id);
        if (view==null) {
            var next=opening.get(id);
            if (next==null || next.token!=token || next.openBase==null || !available(next) ||
                    !api.host.menuActive(id,token) && !api.host.menuClosing(id,token)) return;
            settleOpening(next,slots);
            return;
        }
        if (view.token!=token || !attached(view) && !(accessible(view) && api.host.menuClosing(id,token))) return;
        if (slots.size()!=view.top.contents.size()) throw new IllegalArgumentException("Invalid menu snapshot");
        publish(view.top,slots);
    }

    private View cursorView(Player player) {
        api.owner();
        // InventoryView's final cursor methods delegate through HumanEntity. During
        // InventoryOpenEvent they must never address a previous native window.
        var next=opening.get(player.getUniqueId());
        if (next!=null && next.openEvent && next.player==player) {
            if (available(next)) return next;
            throw new IllegalStateException("Retired opening menu");
        }
        var view=active.get(player.getUniqueId());
        if (view!=null && view.player==player && view.closing && available(view)) return view;
        if (!live(view) || view.player!=player) throw new IllegalStateException("No active plugin cursor");
        return view;
    }

    private StackData carried(View view) {
        return view.pending ? view.stagedCursor : view.closing ? StackData.EMPTY : api.host.menuCursor(view.id,view.token);
    }

    ItemStack cursor(Player player) {
        var data=carried(cursorView(player));
        return data.amount()==0 ? new ItemStack(org.bukkit.Material.AIR) : api.stack(data);
    }

    void cursor(Player player,ItemStack item) {
        var view=cursorView(player);
        if (view.closing) throw new IllegalStateException("Native cursor already returned");
        long revision=view.cursorRevision;
        var before=carried(view);
        var data=api.encode(item);
        if (cursorView(player)!=view || view.closing || view.cursorRevision!=revision || !before.equals(carried(view)))
            throw new IllegalStateException("Menu cursor changed during write");
        if (view.pending) view.stagedCursor=data;
        else api.host.menuCursor(view.id,view.token,data);
        view.cursorRevision++;
    }

    boolean click(MenuClick click) {
        api.owner();
        var view=active.get(click.player());
        if (view==null || view.token!=click.token() || !live(view)) return false;
        var event=MenuClicks.event(view,click);
        return event!=null && api.runtime.forward(event,()->live(view)) && !event.isCancelled() && live(view);
    }

    boolean drag(MenuDrag drag) {
        api.owner();
        var view=active.get(drag.player());
        if (view==null || view.token!=drag.token() || !live(view)) return false;
        return drag(view,drag,()->live(view));
    }

    boolean drag(InventoryView view,MenuDrag drag,java.util.function.BooleanSupplier live) {
        if (drag.changes().isEmpty()) return false;
        int count=view.getTopInventory().getSize()+36;
        var changes=new LinkedHashMap<Integer,ItemStack>();
        for (var entry:drag.changes().entrySet()) {
            int raw=entry.getKey();
            if (raw<0 || raw>=count) return false;
            changes.put(raw,api.stack(entry.getValue()));
        }
        var event=new InventoryDragEvent(view,api.stack(drag.after()),api.stack(drag.before()),drag.right(),
                Collections.unmodifiableMap(changes));
        // The map is read-only, its ItemStacks are mutable. Do not apply a
        // distribution different from the one inspected by the listeners.
        if (!api.runtime.forward(event,live) || event.isCancelled() || !live.getAsBoolean()) return false;
        var cursor=event.getCursor();
        try {
            if (!drag.after().equals(api.encode(cursor))) return false;
            for (var change:changes.entrySet())
                if (!drag.changes().get(change.getKey()).equals(api.encode(change.getValue()))) return false;
        } catch (Throwable invalid) { PluginAccess.fatal(invalid);return false; }
        // Reading a plugin-supplied cursor can re-enter the event or close the view.
        return live.getAsBoolean() && !event.isCancelled() && event.getCursor()==cursor;
    }

    private final class View extends InventoryView {
        final Player player;
        final UUID id;
        final MenuInventory top;
        final long token;
        Binding binding;
        List<StackData> openBase;
        boolean pending=true,openEvent,closing,retired;
        StackData stagedCursor=StackData.EMPTY;
        long cursorRevision;

        View(Player player,MenuInventory top,long token) {
            this.player=player;
            id=player.getUniqueId();
            this.top=top;
            this.token=token;
        }
        private void require() {
            api.owner();
            if (!available(this) || !pending && !closing && !api.host.menuActive(id,token))
                throw new IllegalStateException("Retired menu view");
        }
        @Override public Inventory getTopInventory() { require();return top; }
        @Override public Inventory getBottomInventory() { require();return player.getInventory(); }
        @Override public Player getPlayer() {
            require();
            var next=opening.get(id);
            // The final InventoryView cursor and close methods delegate through
            // this player. Only the pending view may do so during its open event.
            if (next!=null && next!=this && next.openEvent)
                throw new IllegalStateException("Another menu is opening");
            return player;
        }
        @Override public InventoryType getType() { require();return InventoryType.CHEST; }
        @Override public Component title() { require();return top.title; }
        @Override public String getTitle() { return LegacyComponentSerializer.legacySection().serialize(title()); }
        @Override public String getOriginalTitle() { return getTitle(); }
        @Override public void setTitle(String title) { require();throw new UnsupportedOperationException("Fixed menu title"); }
        @Override public ItemStack getItem(int raw) {
            require();
            if (raw>=countSlots()) throw new IllegalArgumentException("Not a menu slot: "+raw);
            if (raw>=top.contents.size()+36) return null;
            return super.getItem(raw);
        }
        private StackData slotData(int raw) {
            if (raw>=top.contents.size()) return api.host.item(id,convertSlot(raw));
            Menus.this.check(top);
            return top.contents.get(raw);
        }
        @Override public void setItem(int raw,ItemStack item) {
            require();
            if (raw<0 || raw>=top.contents.size()+36) throw new IllegalArgumentException("Not a menu slot: "+raw);
            // Stack getters can reopen this inventory or replace a slot in the current view.
            if (item!=null && item.getClass()!=ItemStack.class) {
                var before=slotData(raw);
                item=api.stack(api.encode(item));
                require();
                if (!before.equals(slotData(raw))) throw new IllegalStateException("Menu slot changed during write: "+raw);
            }
            super.setItem(raw,item);
        }
    }
}

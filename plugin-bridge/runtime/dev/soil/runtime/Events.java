package dev.soil.runtime;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.function.BooleanSupplier;
import io.papermc.paper.plugin.PermissionManager;
import org.bukkit.event.*;
import org.bukkit.plugin.*;

abstract class Events extends Permissions implements PluginManager {
    private final SoilLoader factory=new SoilLoader();
    // Each completed disable gives its owner a new, globally ordered cycle.
    // Transaction dispatch can then use one scalar instead of a per-listener map.
    private long enableSequence;
    final long nextEnableCycle() { return ++enableSequence; }
    long listenerCycle(Plugin p) { return isPluginEnabled(p) ? 0 : -1; }
    abstract boolean primary();
    final void owner() {
        if (!primary()) throw new IllegalStateException("Live server access requires the Forge server thread");
    }
    public final void registerInterface(Class<? extends PluginLoader> type) { throw noReload(); }
    public final Plugin loadPlugin(File file) throws InvalidPluginException { return factory.loadPlugin(file); }
    public final Plugin[] loadPlugins(File dir) { throw noReload(); }
    public final void clearPlugins() { throw noReload(); }
    public final void overridePermissionManager(Plugin plugin,PermissionManager provider) {
        throw new UnsupportedOperationException("Permission manager replacement requires a dedicated provider adapter");
    }
    private static UnsupportedOperationException noReload() {
        return new UnsupportedOperationException("The plugin graph is fixed until server restart");
    }
    public boolean useTimings() { return false; }
    private static HandlerList list(Class<? extends Event> type) {
        // A child can share its parent's list. Only the absence of a declaration
        // permits inheritance, never a malformed or failing accessor.
        for (Class<?> owner=type;owner!=Event.class && Event.class.isAssignableFrom(owner);owner=owner.getSuperclass()) {
            Method method;
            try { method=owner.getDeclaredMethod("getHandlerList"); }
            catch (NoSuchMethodException absent) { continue; }
            if (!Modifier.isStatic(method.getModifiers()) || !HandlerList.class.isAssignableFrom(method.getReturnType())
                    || !method.trySetAccessible()) break;
            try {
                if (method.invoke(null) instanceof HandlerList handlers) return handlers;
                break;
            } catch (ReflectiveOperationException e) {
                PluginAccess.fatal(e);
                var failure=new IllegalPluginAccessException("Failed getHandlerList on "+type.getName());
                failure.initCause(PluginAccess.root(e));
                throw failure;
            }
        }
        throw new IllegalPluginAccessException("Missing or invalid static getHandlerList on "+type.getName());
    }
    private long check(Listener listener,Plugin p) {
        if (listener==null) throw new IllegalArgumentException("Listener cannot be null");
        if (p==null) throw new IllegalArgumentException("Plugin cannot be null");
        owner();
        long cycle=listenerCycle(p);
        if (cycle<0) throw new IllegalPluginAccessException("Disabled plugin "+p.getName());
        return cycle;
    }
    private void requireCycle(Plugin p,long cycle) {
        if (listenerCycle(p)!=cycle)
            throw new IllegalPluginAccessException("Plugin changed during listener registration: "+p.getName());
    }
    public final void registerEvents(Listener listener,Plugin p) {
        long cycle=check(listener,p);
        // Resolve every accessor before publishing anything. Several event
        // types may share a list, so retain each group in discovery order.
        record Batch(HandlerList list,Set<RegisteredListener> handlers) {}
        var batches=new ArrayList<Batch>();
        // Both the accessor and a custom HandlerList can run plugin code.
        var scanned=factory.createRegisteredListeners(listener,p);
        requireCycle(p,cycle);
        scanned.forEach((type,handlers)->{
            var target=list(type);
            requireCycle(p,cycle);
            batches.add(new Batch(target,handlers));
        });
        int attempted=0;
        try {
            for (var batch:batches) {
                attempted++;
                batch.list().registerAll(batch.handlers());
                requireCycle(p,cycle);
            }
        } catch (RuntimeException | Error failure) {
            PluginAccess.fatal(failure);
            // A custom list can throw after inserting a handler. Undo only
            // this call's registrations, including the partly added group.
            while (attempted>0) {
                var batch=batches.get(--attempted);
                for (var handler:batch.handlers()) rollback(batch.list(),handler,failure);
            }
            throw failure;
        }
    }
    private static void rollback(HandlerList list,RegisteredListener handler,Throwable failure) {
        try { list.unregister(handler); }
        catch (RuntimeException | Error cleanup) {
            PluginAccess.fatal(cleanup);
            if (cleanup!=failure) failure.addSuppressed(cleanup);
        }
    }
    public final void registerEvent(Class<? extends Event> type,Listener listener,EventPriority priority,EventExecutor executor,Plugin p) {
        registerEvent(type,listener,priority,executor,p,false);
    }
    public final void registerEvent(Class<? extends Event> type,Listener listener,EventPriority priority,EventExecutor executor,
                                    Plugin p,boolean ignoreCancelled) {
        if (type==null) throw new IllegalArgumentException("Event class cannot be null");
        if (priority==null) throw new IllegalArgumentException("Priority cannot be null");
        if (executor==null) throw new IllegalArgumentException("Executor cannot be null");
        long cycle=check(listener,p);
        // The annotation scanner already filters by type. Dynamically registered
        // executors need the same guard when sibling events share a list.
        var handlers=list(type);
        requireCycle(p,cycle);
        var handler=new RegisteredListener(listener,executor,priority,p,ignoreCancelled) {
            @Override public void callEvent(Event event) throws EventException {
                if (type.isInstance(event)) super.callEvent(event);
            }
        };
        try {
            handlers.register(handler);
            requireCycle(p,cycle);
        } catch (RuntimeException | Error failure) {
            PluginAccess.fatal(failure);
            rollback(handlers,handler,failure);
            throw failure;
        }
    }
    static boolean listening(HandlerList list) { return list.getRegisteredListeners().length!=0; }
    void beforeListeners(Event event) {}
    public final void callEvent(Event event) {
        dispatchEvent(event);
    }
    // Stale handlers must not act on a transaction after a previous listener
    // unregistered them or restarted their owner.
    @SuppressWarnings("deprecation")
    private static boolean transactional(Event event) {
        return event instanceof org.bukkit.event.inventory.InventoryEvent ||
                event instanceof org.bukkit.event.inventory.InventoryMoveItemEvent ||
                event instanceof org.bukkit.event.inventory.InventoryPickupItemEvent ||
                event instanceof org.bukkit.event.player.PlayerBucketEvent ||
                event instanceof org.bukkit.event.player.PlayerMoveEvent ||
                event instanceof org.bukkit.event.player.PlayerInteractEntityEvent ||
                event instanceof io.papermc.paper.event.player.PlayerItemFrameChangeEvent ||
                event instanceof org.bukkit.event.player.PlayerDropItemEvent ||
                event instanceof org.bukkit.event.player.PlayerSwapHandItemsEvent ||
                event instanceof org.bukkit.event.player.PlayerItemHeldEvent ||
                event instanceof org.bukkit.event.player.PlayerCommandSendEvent ||
                event instanceof org.bukkit.event.player.PlayerPickupItemEvent ||
                event instanceof org.bukkit.event.entity.EntityPickupItemEvent ||
                event instanceof org.bukkit.event.player.PlayerInteractEvent ||
                event instanceof org.bukkit.event.block.BlockPlaceEvent ||
                event instanceof org.bukkit.event.block.BlockBreakEvent;
    }
    private static boolean contains(RegisteredListener[] current,RegisteredListener handler) {
        for (var entry:current) if (entry==handler) return true;
        return false;
    }
    // A failed listener cannot give consent to a transaction.
    final boolean dispatchEvent(Event event) {
        return dispatchEvent(event,null);
    }
    final boolean dispatchEvent(Event event,BooleanSupplier live) {
        if (event.isAsynchronous()==primary())
            throw new IllegalStateException(event.getEventName()+" fired on the wrong thread");
        beforeListeners(event);
        boolean success=true;
        var handlers=event.getHandlers();
        var snapshot=handlers.getRegisteredListeners();
        if (snapshot.length==0) return true;
        boolean recheck=transactional(event);
        long started=recheck ? enableSequence : 0;
        for (var handler:snapshot) {
            Plugin p=handler.getPlugin();
            if (!p.isEnabled()) continue;
            if (recheck) {
                // A closing owner may settle its inventory, but cannot start a new guarded action.
                if (live!=null || started!=enableSequence) {
                    long cycle=listenerCycle(p);
                    if (cycle>started || live!=null && cycle<0) continue;
                }
                var current=handlers.getRegisteredListeners();
                if (current!=snapshot && !contains(current,handler)) continue;
            }
            // A previous listener can retire the target without failing or cancelling the event.
            if (live!=null && !live.getAsBoolean()) break;
            try { PluginAccess.call(p,()->{handler.callEvent(event);return null;}); }
            catch(Throwable t) { success=false;PluginAccess.error(p.getName()+" "+event.getEventName(),t); }
        }
        return success;
    }
}

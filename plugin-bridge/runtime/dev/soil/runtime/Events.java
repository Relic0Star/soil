package dev.soil.runtime;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;
import io.papermc.paper.plugin.PermissionManager;
import org.bukkit.event.*;
import org.bukkit.plugin.*;

abstract class Events extends Permissions implements PluginManager {
    private final SoilLoader factory=new SoilLoader();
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
    private void check(Listener listener,Plugin p) {
        if (listener==null) throw new IllegalArgumentException("Listener cannot be null");
        if (p==null) throw new IllegalArgumentException("Plugin cannot be null");
        owner();
        if (!isPluginEnabled(p)) throw new IllegalPluginAccessException("Disabled plugin "+p.getName());
    }
    public final void registerEvents(Listener listener,Plugin p) {
        check(listener,p);
        // Resolve every accessor before publishing anything. Several event
        // types may share a list, so retain each group in discovery order.
        record Batch(HandlerList list,Set<RegisteredListener> handlers) {}
        var batches=new ArrayList<Batch>();
        factory.createRegisteredListeners(listener,p).forEach((type,handlers)->
                batches.add(new Batch(list(type),handlers)));
        int attempted=0;
        try {
            for (var batch:batches) {
                attempted++;
                batch.list().registerAll(batch.handlers());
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
        check(listener,p);
        // The annotation scanner already filters by type. Dynamically registered
        // executors need the same guard when sibling events share a list.
        var handlers=list(type);
        var handler=new RegisteredListener(listener,executor,priority,p,ignoreCancelled) {
            @Override public void callEvent(Event event) throws EventException {
                if (type.isInstance(event)) super.callEvent(event);
            }
        };
        try { handlers.register(handler); }
        catch (RuntimeException | Error failure) {
            PluginAccess.fatal(failure);
            rollback(handlers,handler,failure);
            throw failure;
        }
    }
    static boolean listening(HandlerList list) { return list.getRegisteredListeners().length!=0; }
    void beforeListeners(Event event) {}
    public final void callEvent(Event event) {
        if (event.isAsynchronous()==primary())
            throw new IllegalStateException(event.getEventName()+" fired on the wrong thread");
        beforeListeners(event);
        for (var handler:event.getHandlers().getRegisteredListeners()) {
            Plugin p=handler.getPlugin();
            if (!p.isEnabled()) continue;
            try { PluginAccess.call(p,()->{handler.callEvent(event);return null;}); }
            catch(Throwable t) { PluginAccess.error(p.getName()+" "+event.getEventName(),t); }
        }
    }
}

package dev.soil.runtime;

import java.io.File;
import java.lang.reflect.Method;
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
        try {
            Method method=type.getMethod("getHandlerList");
            if (!method.trySetAccessible()) throw new IllegalAccessException(type.getName());
            return (HandlerList)method.invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("Missing getHandlerList on "+type.getName(),e);
        }
    }
    private void check(Plugin p) {
        owner();
        if (!isPluginEnabled(p)) throw new IllegalPluginAccessException("Disabled plugin "+p.getName());
    }
    public final void registerEvents(Listener listener,Plugin p) {
        check(p);
        factory.createRegisteredListeners(listener,p).forEach((type,handlers)->list(type).registerAll(handlers));
    }
    public final void registerEvent(Class<? extends Event> type,Listener listener,EventPriority priority,EventExecutor executor,Plugin p) {
        registerEvent(type,listener,priority,executor,p,false);
    }
    public final void registerEvent(Class<? extends Event> type,Listener listener,EventPriority priority,EventExecutor executor,
                                    Plugin p,boolean ignoreCancelled) {
        check(p);
        list(type).register(new RegisteredListener(listener,executor,priority,p,ignoreCancelled));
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

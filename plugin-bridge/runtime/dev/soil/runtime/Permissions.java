package dev.soil.runtime;

import io.papermc.paper.plugin.PermissionManager;
import java.util.*;
import org.bukkit.permissions.*;
import org.bukkit.plugin.SimplePluginManager;

/**
 * Paper 1.20.1 delegates calls from SimplePluginManager to us. Retain the actual
 * manager's collections so permission providers see new declarations and defaults.
 * Read through the manager each time because a provider may wrap a collection.
 */
abstract class Permissions implements PermissionManager {
    abstract void owner();
    private SimplePluginManager manager;
    // The loader owns declarations made during construction, onLoad and
    // onEnable, including calls made before a JavaPlugin instance is ready.
    private final Map<ExtensionLoader,Map<String,Permission>> declarations=new IdentityHashMap<>();
    // Keep Paper's weak subscription maps. Most plugins only use the built-in
    // player or console, so they need no scan at shutdown.
    private final Set<ExtensionLoader> observers=Collections.newSetFromMap(new IdentityHashMap<>());
    // Only the owner thread changes defaults. A subscriber may ask for another
    // recalculation while processing one, including through a different node.
    private final Set<Permissible> refreshing=Collections.newSetFromMap(new IdentityHashMap<>());
    final synchronized void openPermissions(ExtensionLoader loader) {
        declarations.computeIfAbsent(loader,k->new LinkedHashMap<>());
    }
    final void closePermissions(ExtensionLoader loader) {
        boolean changed=false;
        synchronized(this) {
            var registered=declarations.remove(loader);
            if (registered==null) return;
            if (observers.remove(loader)) {
                java.util.function.Predicate<Permissible> owned=p->p.getClass().getClassLoader()==loader;
                manager.defSubs.values().forEach(set->set.keySet().removeIf(owned));
                manager.permSubs.values().removeIf(set->set.keySet().removeIf(owned) && set.isEmpty());
            }
            for (var entry:registered.entrySet()) {
                // A plugin-defined Permission may no longer be usable after
                // onDisable. Keep the key captured at registration.
                if (manager.permissions.get(entry.getKey())!=entry.getValue()) continue;
                manager.permissions.remove(entry.getKey());
                defaults(entry.getValue(),false);
                changed=true;
            }
        }
        // Recalculate once after removing the whole set. Subscribers may
        // call the permission manager again while they refresh.
        if (changed) refresh();
    }
    final void attachPermissions(SimplePluginManager value) { manager=Objects.requireNonNull(value); }
    private static String key(String s) { return s.toLowerCase(Locale.ROOT); }
    public synchronized Permission getPermission(String name) { return manager.permissions.get(key(name)); }
    private synchronized void defaults(Permission p,boolean add) {
        for (var entry:manager.defaultPerms.entrySet()) {
            if (!add || !p.getDefault().getValue(entry.getKey())) entry.getValue().remove(p);
            else entry.getValue().add(p);
        }
    }
    public void addPermission(Permission p) {
        // A direct service call can run another plugin under its caller's
        // context loader. Prefer the provider's actual frame in that case.
        var loader=PluginExecutors.caller();
        if (loader==null && Thread.currentThread().getContextClassLoader() instanceof ExtensionLoader context)
            loader=context;
        addPermission(loader,p);
    }
    final void addPermission(ExtensionLoader loader,Permission p) {
        owner();
        synchronized(this) {
            String name=key(p.getName());
            if (manager.permissions.containsKey(name)) throw new IllegalArgumentException("Duplicate permission "+name);
            var registered=declarations.get(loader);
            if (loader!=null && registered==null) throw new IllegalStateException("Plugin permission registration is closed");
            manager.permissions.put(name,p);
            if (registered!=null) registered.put(name,p);
            defaults(p,true);
        }
        refresh();
    }
    public void addPermissions(List<Permission> list) { for (var permission:list) addPermission(permission); }
    public void removePermission(Permission p) {
        owner();
        synchronized(this) {
            String name=key(p.getName());
            if (manager.permissions.get(name)!=p) return;
            manager.permissions.remove(name);
            // The very same Permission instance can be registered again by
            // another plugin after an explicit removal.
            declarations.values().forEach(map->map.remove(name));
            defaults(p,false);
        }
        refresh();
    }
    public void removePermission(String name) {
        var permission=getPermission(name);
        if (permission!=null) removePermission(permission);
    }
    public void clearPermissions() {
        owner();
        synchronized(this) {
            manager.permissions.clear();
            manager.defaultPerms.values().forEach(Set::clear);
            declarations.values().forEach(Map::clear);
        }
        refresh();
    }
    public synchronized Set<Permission> getPermissions() { return new LinkedHashSet<>(manager.permissions.values()); }
    public synchronized Set<Permission> getDefaultPermissions(boolean operator) {
        return new LinkedHashSet<>(manager.defaultPerms.get(operator));
    }
    private boolean observe(Permissible p) {
        // A player subscribing during another plugin's callback still belongs
        // to its login. Only retire observers implemented by the plugin itself.
        if (p.getClass().getClassLoader() instanceof ExtensionLoader loader) {
            if (!declarations.containsKey(loader)) return false;
            observers.add(loader);
        }
        return true;
    }
    public synchronized void subscribeToPermission(String name,Permissible p) {
        if (!observe(p)) return;
        manager.permSubs.computeIfAbsent(key(name),k->new WeakHashMap<>()).put(p,true);
    }
    public synchronized void unsubscribeFromPermission(String name,Permissible p) {
        var set=manager.permSubs.get(key(name));
        if (set!=null && set.remove(p)!=null && set.isEmpty()) manager.permSubs.remove(key(name));
    }
    public synchronized Set<Permissible> getPermissionSubscriptions(String name) {
        var subscribers=manager.permSubs.get(key(name));
        return subscribers==null ? Set.of() : new HashSet<>(subscribers.keySet());
    }
    public synchronized void subscribeToDefaultPerms(boolean operator,Permissible p) {
        if (!observe(p)) return;
        manager.defSubs.computeIfAbsent(operator,k->new WeakHashMap<>()).put(p,true);
    }
    public synchronized void unsubscribeFromDefaultPerms(boolean operator,Permissible p) {
        var set=manager.defSubs.get(operator);
        if (set!=null) set.remove(p);
    }
    public synchronized Set<Permissible> getDefaultPermSubscriptions(boolean operator) {
        return new HashSet<>(manager.defSubs.getOrDefault(operator,Map.of()).keySet());
    }
    private synchronized boolean subscribed(Permissible p) {
        for (var set:manager.defSubs.values()) if (set.containsKey(p)) return true;
        return false;
    }
    public void recalculatePermissionDefaults(Permission p) {
        synchronized(this) {
            if (getPermission(p.getName())!=p) return;
            // The Permission constructor can call us before registration.
            // For live declarations reject asynchronous mutation before any
            // write, not midway through notifying player subscribers.
            owner();
            defaults(p,true);
        }
        refresh();
    }
    private void refresh() {
        var dirty=getDefaultPermSubscriptions(true);
        dirty.addAll(getDefaultPermSubscriptions(false));
        // A third-party subscriber cannot stop other players from dropping
        // cached grants. Run callbacks outside the manager's monitor.
        for (var subscriber:dirty) {
            if (!refreshing.add(subscriber)) continue;
            try {
                if (subscriber.getClass().getClassLoader() instanceof ExtensionLoader loader) {
                    // An earlier callback can disable another subscriber's plugin.
                    if (!subscribed(subscriber)) continue;
                    PluginAccess.call(loader,()->{ subscriber.recalculatePermissions();return null; });
                } else subscriber.recalculatePermissions();
            }
            catch (Throwable failure) { PluginAccess.error("Refreshing permission subscriber",failure); }
            finally { refreshing.remove(subscriber); }
        }
    }
}

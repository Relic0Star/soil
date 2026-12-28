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
class Permissions implements PermissionManager {
    private SimplePluginManager manager;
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
        synchronized(this) {
            String name=key(p.getName());
            if (manager.permissions.containsKey(name)) throw new IllegalArgumentException("Duplicate permission "+p.getName());
            manager.permissions.put(name,p);
            defaults(p,true);
        }
        refresh();
    }
    public void addPermissions(List<Permission> list) { for (var permission:list) addPermission(permission); }
    public void removePermission(Permission p) {
        synchronized(this) {
            if (getPermission(p.getName())!=p) return;
            manager.permissions.remove(key(p.getName()));
            defaults(p,false);
        }
        refresh();
    }
    public void removePermission(String name) {
        var permission=getPermission(name);
        if (permission!=null) removePermission(permission);
    }
    public void clearPermissions() {
        synchronized(this) {
            manager.permissions.clear();
            manager.defaultPerms.values().forEach(Set::clear);
        }
        refresh();
    }
    public synchronized Set<Permission> getPermissions() { return new LinkedHashSet<>(manager.permissions.values()); }
    public synchronized Set<Permission> getDefaultPermissions(boolean operator) {
        return new LinkedHashSet<>(manager.defaultPerms.get(operator));
    }
    public synchronized void subscribeToPermission(String name,Permissible p) {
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
        manager.defSubs.computeIfAbsent(operator,k->new WeakHashMap<>()).put(p,true);
    }
    public synchronized void unsubscribeFromDefaultPerms(boolean operator,Permissible p) {
        var set=manager.defSubs.get(operator);
        if (set!=null) set.remove(p);
    }
    public synchronized Set<Permissible> getDefaultPermSubscriptions(boolean operator) {
        return new HashSet<>(manager.defSubs.getOrDefault(operator,Map.of()).keySet());
    }
    public void recalculatePermissionDefaults(Permission p) {
        synchronized(this) {
            if (getPermission(p.getName())!=p) return;
            defaults(p,true);
        }
        refresh();
    }
    private void refresh() {
        var dirty=getDefaultPermSubscriptions(true);
        dirty.addAll(getDefaultPermSubscriptions(false));
        dirty.forEach(Permissible::recalculatePermissions);
    }
}

package dev.soil.runtime;

import java.util.*;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.IllegalPluginAccessException;

/** Server-local plugin metadata. Targets are session objects, world UUIDs or block coordinates. */
final class Metadata {
    private record Key(Object target,String name) {}
    private final Map<Key,Map<Plugin,MetadataValue>> values=new HashMap<>();
    private final PluginRuntime runtime;
    Metadata(PluginRuntime runtime) { this.runtime=runtime; }
    Object access(Object target,String method,Object[] args) {
        var key=new Key(target,Objects.requireNonNull((String)args[0]));
        if (method.equals("hasMetadata") || method.equals("getMetadata")) {
            synchronized(values) {
                var fields=values.get(key);
                if (method.equals("hasMetadata")) return fields!=null && !fields.isEmpty();
                return fields==null ? List.of() : List.copyOf(fields.values());
            }
        }
        runtime.owner();
        if (method.equals("setMetadata")) {
            var value=Objects.requireNonNull((MetadataValue)args[1]);
            Plugin plugin=Objects.requireNonNull(value.getOwningPlugin());
            if (!runtime.isPluginEnabled(plugin)) throw new IllegalPluginAccessException("Disabled metadata owner");
            synchronized(values) {
                values.computeIfAbsent(key,k->new IdentityHashMap<>()).put(plugin,value);
            }
        } else if (method.equals("removeMetadata")) {
            var plugin=Objects.requireNonNull((Plugin)args[1]);
            synchronized(values) {
                var fields=values.get(key);
                if (fields!=null && fields.remove(plugin)!=null && fields.isEmpty()) values.remove(key);
            }
        } else throw new IllegalArgumentException(method);
        return null;
    }
    void detach(Plugin plugin) {
        synchronized(values) {
            values.values().removeIf(map->{map.remove(plugin);return map.isEmpty();});
        }
    }
    void retire(Object target) {
        synchronized(values) { values.keySet().removeIf(k->k.target==target); }
    }
    void clear() { synchronized(values) { values.clear(); } }
}

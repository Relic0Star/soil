package dev.soil.runtime;

import dev.soil.contract.Bridge.Host;
import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.EntityType;

final class TagIndex {
    private static final Map<String,Class<?>> TYPES=Map.of("blocks",Material.class,"items",Material.class,
            "fluids",Fluid.class,"entity_types",EntityType.class,"game_events",GameEvent.class);
    private final Host host;
    private final Registries registries;
    private final Map<String,Map<NamespacedKey,Tag<?>>> data=new HashMap<>();
    TagIndex(Host host,Registries registries) { this.host=host;this.registries=registries; }
    Tag<?> get(String category,NamespacedKey name,Class<?> type) { return load(category,type).get(name); }
    Collection<Tag<?>> values(String category,Class<?> type) { return load(category,type).values(); }
    synchronized void reload() { data.clear(); }
    private synchronized Map<NamespacedKey,Tag<?>> load(String category,Class<?> type) {
        if (TYPES.get(category)!=type) throw new IllegalArgumentException("Wrong tag type "+category+" "+type);
        var index=data.get(category);
        if (index!=null) return index;
        var tags=host.tags(category);
        var result=new LinkedHashMap<NamespacedKey,Tag<?>>();
        for (var entry:new TreeMap<>(tags).entrySet()) {
            var name=NamespacedKey.fromString(entry.getKey());
            var keys=entry.getValue();
            if (name==null) continue;
            result.put(name,new Tag<Keyed>() {
                public NamespacedKey getKey() { return name; }
                public boolean isTagged(Keyed element) { return type.isInstance(element) && keys.contains(element.getKey().toString()); }
                public Set<Keyed> getValues() {
                    var registry=registries.get(type);
                    var values=new LinkedHashSet<Keyed>();
                    if (registry!=null) for (String id:new TreeSet<>(keys)) {
                        var key=NamespacedKey.fromString(id);
                        if (key==null) continue;
                        var value=registry.get(key);
                        if (value!=null) values.add(value);
                    }
                    return Collections.unmodifiableSet(values);
                }
            });
        }
        var snapshot=Collections.unmodifiableMap(result);
        data.put(category,snapshot);
        return snapshot;
    }
}

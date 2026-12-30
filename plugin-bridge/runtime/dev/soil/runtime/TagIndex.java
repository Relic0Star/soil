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
    private record Snapshot(Map<NamespacedKey,Tag<?>> tags,Map<NamespacedKey,Set<String>> members) {}
    // Only the server owner writes. Readers, including plugins holding Tag constants,
    // see one complete set of bindings even when multiple registries have changed.
    private volatile Map<String,Snapshot> data=Map.of();
    TagIndex(Host host,Registries registries) { this.host=host;this.registries=registries; }
    Tag<?> get(String category,NamespacedKey name,Class<?> type) { return load(category,type).get(name); }
    Collection<Tag<?>> values(String category,Class<?> type) { return load(category,type).values(); }
    void reload() {
        var next=new HashMap<String,Snapshot>();
        for (String category:data.keySet()) next.put(category,read(category,TYPES.get(category)));
        data=Map.copyOf(next);
    }
    private Map<NamespacedKey,Tag<?>> load(String category,Class<?> type) {
        if (TYPES.get(category)!=type) throw new IllegalArgumentException("Wrong tag type "+category+" "+type);
        var index=data.get(category);
        if (index!=null) return index.tags();
        index=read(category,type);
        var next=new HashMap<>(data);
        next.put(category,index);
        data=Map.copyOf(next);
        return index.tags();
    }
    private Snapshot read(String category,Class<?> type) {
        if (!host.primary()) throw new IllegalStateException("Loading tags requires the Forge server thread");
        var registry=registries.get(type);
        var previous=data.get(category);
        var result=new LinkedHashMap<NamespacedKey,Tag<?>>();
        var members=new HashMap<NamespacedKey,Set<String>>();
        for (var entry:new TreeMap<>(host.tags(category)).entrySet()) {
            var name=NamespacedKey.fromString(entry.getKey());
            if (name==null) continue;
            members.put(name,Set.copyOf(entry.getValue()));
            if (previous!=null && previous.tags().containsKey(name)) {
                result.put(name,previous.tags().get(name));
                continue;
            }
            result.put(name,new Tag<Keyed>() {
                private Set<String> keys() { return data.get(category).members().getOrDefault(name,Set.of()); }
                public NamespacedKey getKey() { return name; }
                public boolean isTagged(Keyed element) { return type.isInstance(element) && keys().contains(element.getKey().toString()); }
                public Set<Keyed> getValues() {
                    var values=new LinkedHashSet<Keyed>();
                    if (registry!=null) for (String id:new TreeSet<>(keys())) {
                        var key=NamespacedKey.fromString(id);
                        if (key==null) continue;
                        var value=registry.get(key);
                        if (value!=null) values.add(value);
                    }
                    return Collections.unmodifiableSet(values);
                }
            });
        }
        return new Snapshot(Collections.unmodifiableMap(result),Map.copyOf(members));
    }
}

package dev.soil.runtime;

import dev.soil.contract.Bridge.Host;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Stream;
import org.bukkit.*;
import org.bukkit.generator.structure.Structure;
import org.bukkit.generator.structure.StructureType;
import org.bukkit.inventory.meta.trim.*;

/** Registry values originate from this server, including keys added by mods. */
final class Registries {
    private final Host host;
    private final Map<Class<?>,Registry<?>> indices=new HashMap<>();
    Registries(Host host) { this.host=host; }
    synchronized Registry<?> get(Class<?> type) {
        Registry<?> old=indices.get(type);
        if (old!=null) return old;
        Registry<?> index;
        if (type==MusicInstrument.class) index=index("instrument",key->new MusicInstrument() {
            public NamespacedKey getKey() { return key; }
            public String translationKey() { return "instrument."+key.getNamespace()+"."+key.getKey().replace('/','.'); }
        });
        else if (type==GameEvent.class) index=index("game_event",key->new GameEvent() {
            public NamespacedKey getKey() { return key; }
        });
        else if (type==StructureType.class) index=index("worldgen/structure_type",key->new StructureType() {
            public NamespacedKey getKey() { return key; }
        });
        else if (type==Structure.class) {
            var data=host.registry("worldgen/structure");
            index=new Index<>(data.keySet(),key->new Structure() {
                public NamespacedKey getKey() { return key; }
                public StructureType getStructureType() {
                    String id=data.get(key.toString());
                    return id==null || id.isEmpty() ? null : Registry.STRUCTURE_TYPE.get(NamespacedKey.fromString(id));
                }
            });
        }
        else if (type==TrimMaterial.class) index=index("trim_material",key->new TrimMaterial() {
            public NamespacedKey getKey() { return key; }
        });
        else if (type==TrimPattern.class) index=index("trim_pattern",key->new TrimPattern() {
            public NamespacedKey getKey() { return key; }
        });
        else if (type==io.papermc.paper.world.structure.ConfiguredStructure.class)
            index=new Index<Keyed>(Set.of(),key->null);
        else if (type.isEnum() && Keyed.class.isAssignableFrom(type)) {
            var byName=new TreeMap<String,Keyed>();
            for (Object entry:type.getEnumConstants()) {
                if (entry instanceof Material material && material.isLegacy()) continue;
                try {
                    var keyed=(Keyed)entry;
                    if (keyed.getKey()!=null) byName.put(keyed.getKey().toString(),keyed);
                } catch (IllegalArgumentException ignored) { /* Enum values without registry keys. */ }
            }
            index=new Index<>(byName.keySet(),key->byName.get(key.toString()));
        } else return null;
        indices.putIfAbsent(type,index);
        return indices.get(type);
    }
    private <T extends Keyed> Registry<T> index(String path,Function<NamespacedKey,T> factory) {
        return new Index<>(host.registry(path).keySet(),factory);
    }
    private static final class Index<T extends Keyed> implements Registry<T> {
        private final Map<NamespacedKey,T> entries=new LinkedHashMap<>();
        private final Function<NamespacedKey,T> factory;
        Index(Set<String> ids,Function<NamespacedKey,T> factory) {
            this.factory=factory;
            for(String id:new TreeSet<>(ids)) entries.put(Objects.requireNonNull(NamespacedKey.fromString(id)),null);
        }
        public synchronized T get(NamespacedKey key) {
            if (!entries.containsKey(key)) return null;
            var value=entries.get(key);
            if (value==null) {
                value=factory.apply(key);
                if (entries.get(key)==null) entries.put(key,value);
                else value=entries.get(key);
            }
            return value;
        }
        public Iterator<T> iterator() { return stream().iterator(); }
        public Stream<T> stream() { return entries.keySet().stream().map(this::get).filter(Objects::nonNull); }
    }
}

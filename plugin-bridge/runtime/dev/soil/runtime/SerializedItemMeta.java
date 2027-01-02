package dev.soil.runtime;

import java.lang.reflect.Modifier;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.configuration.serialization.SerializableAs;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.meta.ItemMeta;

/** The ordinary 1.20.1 Bukkit YAML metadata supported by the item adapter. */
@SerializableAs("ItemMeta")
public abstract class SerializedItemMeta implements ConfigurationSerializable {
    private static final Set<String> FIELDS=Set.of("==","meta-type","display-name","lore","enchants");
    private static final Map<String,Enchantment> LEGACY=new HashMap<>();
    private static final Map<String,String> NAMES=new HashMap<>();
    static {
        // The pinned API's wrappers have keys even before a server registers their delegates.
        for (var field:Enchantment.class.getFields()) {
            int modifiers=field.getModifiers();
            if (field.getType()!=Enchantment.class || !Modifier.isStatic(modifiers) || !Modifier.isFinal(modifiers)) continue;
            try {
                var enchantment=(Enchantment)field.get(null);
                var name=field.getName();
                if (LEGACY.put(name,enchantment)!=null || NAMES.put(enchantment.getKey().toString(),name)!=null)
                    throw new IllegalStateException("Duplicate Bukkit enchantment mapping");
            } catch (IllegalAccessException impossible) { throw new ExceptionInInitializerError(impossible); }
        }
    }
    private SerializedItemMeta() {}
    static void checkVersion(int version) {
        // Only stable material names from the verified kit format and this server's own format.
        if (version!=2730 && version!=3465) throw new IllegalArgumentException("Unsupported item data version");
    }

    static Enchantment byKey(String namespaced) { return LEGACY.get(NAMES.get(namespaced)); }

    private static Component component(Object value) {
        if (!(value instanceof String text)) throw new IllegalArgumentException("Expected ItemMeta text");
        var start=text.stripLeading();
        // A legacy label such as "[VIP] §3Kit" is not a JSON component array.
        if (start.startsWith("[")) {
            var first=start.substring(1).stripLeading();
            if (!first.startsWith("{") && !first.startsWith("[") && !first.startsWith("\"") && !first.startsWith("]"))
                return Messages.legacy(text);
        } else if (!start.startsWith("{") && !start.startsWith("\"")) return Messages.legacy(text);
        try { return GsonComponentSerializer.gson().deserialize(text); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("Invalid ItemMeta component"); }
    }
    private static int level(Object value) {
        if (!(value instanceof Integer n) || n<1 || n>255)
            throw new IllegalArgumentException("Expected an enchantment level from 1 to 255");
        return n;
    }
    public static ItemMeta deserialize(Map<String,Object> data) {
        if (data==null || !"UNSPECIFIC".equals(data.get("meta-type")) ||
                data.containsKey("==") && !"ItemMeta".equals(data.get("==")))
            throw new IllegalArgumentException("Expected ordinary Bukkit ItemMeta");
        for (Object field:data.keySet()) if (!(field instanceof String key) || !FIELDS.contains(key))
            throw new IllegalArgumentException("Unsupported ItemMeta field");

        var meta=Objects.requireNonNull(Bukkit.getItemFactory().getItemMeta(Material.STONE));
        if (data.containsKey("display-name")) meta.displayName(component(data.get("display-name")));
        if (data.containsKey("lore")) {
            if (!(data.get("lore") instanceof List<?> lines)) throw new IllegalArgumentException("Expected ItemMeta lore list");
            meta.lore(lines.stream().map(SerializedItemMeta::component).toList());
        }
        if (data.containsKey("enchants")) {
            if (!(data.get("enchants") instanceof Map<?,?> entries))
                throw new IllegalArgumentException("Expected ItemMeta enchantment map");
            var seen=new HashSet<String>();
            for (var entry:entries.entrySet()) {
                if (!(entry.getKey() instanceof String name)) throw new IllegalArgumentException("Expected enchantment name");
                var enchantment=LEGACY.get(name);
                if (enchantment==null) enchantment=byKey(name);
                if (enchantment==null || !seen.add(enchantment.getKey().toString()) ||
                        !meta.addEnchant(enchantment,level(entry.getValue()),true))
                    throw new IllegalArgumentException("Unsupported or duplicate ItemMeta enchantment");
            }
        }
        return meta;
    }

    // Bukkit catches deserialize failures, tries valueOf, then returns null. ItemStack
    // silently ignores a null meta. Refuse the enclosing item's setVersion instead.
    public static ItemMeta valueOf(Map<String,Object> ignored) {
        return PluginAccess.proxy(ItemMeta.class,"Rejected ItemMeta",(proxy,method,args)->{
            throw new IllegalArgumentException("Cannot use unsupported serialized ItemMeta");
        });
    }

    static Map<String,Object> serialize(String name,List<String> lore,Map<String,Integer> enchantments) {
        var result=new LinkedHashMap<String,Object>();
        result.put("==","ItemMeta"); // Override the proxy class alias installed by YamlRepresenter.
        result.put("meta-type","UNSPECIFIC");
        if (name!=null) result.put("display-name",name);
        if (!lore.isEmpty()) result.put("lore",List.copyOf(lore));
        if (!enchantments.isEmpty()) {
            var entries=new LinkedHashMap<String,Integer>();
            for (var entry:enchantments.entrySet()) {
                var legacy=NAMES.get(entry.getKey());
                if (legacy==null) throw new UnsupportedOperationException("No Bukkit name for native enchantment");
                entries.put(legacy,level(entry.getValue()));
            }
            result.put("enchants",entries);
        }
        return result;
    }
}

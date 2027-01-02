package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.lang.reflect.*;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.*;

/**
 * Keep the native tag opaque and round-trip it exactly until a supported field
 * changes. Unknown keys are preserved by the Forge host on partial edits.
 */
final class ItemAdapter {
    private final Host host;
    final ItemFactory factory;
    ItemAdapter(Host host) {
        this.host=host;
        factory=PluginAccess.proxy(ItemFactory.class,"SoilItemFactory",this::factory);
    }
    private static final class Meta implements InvocationHandler {
        final ItemAdapter adapter;
        final String original;
        final ItemDetails initial;
        final boolean potion;
        PotionItems potionData;
        Map<String,Integer> enchants;
        boolean enchantsChanged;
        String name;
        List<String> lore;
        Integer model;
        int damage,flags;
        boolean unbreakable;
        Meta(ItemAdapter adapter,String original,ItemDetails initial,boolean potion) {
            this.adapter=adapter;
            this.original=original;
            this.initial=initial;
            this.potion=potion;
            name=initial.name();lore=initial.lore();model=initial.model();
            flags=initial.flags();damage=initial.damage();unbreakable=initial.unbreakable();
        }
        ItemMeta view() {
            var type=potion ? PotionItems.View.class : Damageable.class;
            return (ItemMeta)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{type},this);
        }
        ItemMeta copy(boolean asPotion) {
            var copy=new Meta(adapter,original,initial,asPotion);
            copy.name=name;copy.lore=lore;copy.model=model;copy.damage=damage;
            copy.unbreakable=unbreakable;copy.flags=flags;
            if (potionData!=null) copy.potionData=potionData.copy();
            copy.enchants=enchants;
            copy.enchantsChanged=enchantsChanged;
            return copy.view();
        }
        String encode() {
            var now=new ItemDetails(name,lore,model,damage,unbreakable,flags);
            String tag=initial.equals(now) ? original : adapter.host.applyDetails(original,now);
            if (enchantsChanged) tag=adapter.host.applyEnchantments(tag,enchants);
            return potionData==null ? tag : potionData.encode(adapter.host,tag);
        }
        private Map<String,Integer> enchantments() {
            if (enchants==null) enchants=original.isEmpty() ? Map.of() : adapter.host.enchantments(original);
            return enchants;
        }
        private boolean enchant(Enchantment type,Integer level,boolean unsafe) {
            var key=type.getKey().toString();
            if (SerializedItemMeta.byKey(key)==null) throw new IllegalArgumentException("Unknown enchantment");
            if (level!=null) {
                if (level<1 || level>255) return false;
                if (!unsafe) {
                    var known=Enchantment.getByKey(type.getKey());
                    if (known==null) throw new UnsupportedOperationException("Enchantment limits unavailable");
                    if (level<known.getStartLevel() || level>known.getMaxLevel()) return false;
                }
            }
            if (Objects.equals(enchantments().get(key),level)) return false;
            var updated=new LinkedHashMap<>(enchants);
            if (level==null) updated.remove(key);else updated.put(key,level);
            enchants=Collections.unmodifiableMap(updated);
            enchantsChanged=true;
            return true;
        }
        private static Component component(String json) {
            return json==null ? null : GsonComponentSerializer.gson().deserialize(json);
        }
        private static String legacy(String json) {
            return json==null ? "" : LegacyComponentSerializer.legacySection().serialize(component(json));
        }
        public Object invoke(Object target,Method m,Object[] values) throws Throwable {
            Object[] a=values==null ? new Object[0] : values;
            switch(m.getName()) {
                case "toString": case "getAsString": return encode();
                case "equals": return a[0] instanceof ItemMeta meta && adapter.encode(meta).equals(encode());
                case "hashCode": return encode().hashCode();
                case "clone": return copy(potion);
                case "setVersion": SerializedItemMeta.checkVersion((int)a[0]);return null;
                case "serialize": {
                    if (potion || model!=null || flags!=0 || unbreakable || damage!=0 || !adapter.host.serializableItem(original))
                        throw new UnsupportedOperationException("Item cannot be saved without losing native data");
                    return SerializedItemMeta.serialize(name,lore,enchantments());
                }
                case "hasEnchants": return !enchantments().isEmpty();
                case "hasEnchant": return enchantments().containsKey(((Enchantment)a[0]).getKey().toString());
                case "getEnchantLevel": return enchantments().getOrDefault(((Enchantment)a[0]).getKey().toString(),0);
                case "addEnchant": return enchant((Enchantment)a[0],(int)a[1],(boolean)a[2]);
                case "removeEnchant": return enchant((Enchantment)a[0],null,false);
                case "getEnchants": {
                    var result=new LinkedHashMap<Enchantment,Integer>();
                    enchantments().forEach((key,level)->{
                        var type=SerializedItemMeta.byKey(key);
                        if (type==null) throw new UnsupportedOperationException("No Bukkit enchantment "+key);
                        result.put(type,level);
                    });
                    return Collections.unmodifiableMap(result);
                }
                case "hasDisplayName": return name!=null;
                case "getDisplayName": return legacy(name);
                case "displayName": if (a.length==0) return component(name);
                case "setDisplayName": case "setDisplayNameComponent":
                    name=a[0]==null ? null : Messages.json(Messages.component(a[0]));
                    return null;
                case "hasLore": return !lore.isEmpty();
                case "getLore": return lore.isEmpty()?null:new ArrayList<>(lore.stream().map(Meta::legacy).toList());
                case "lore": if (a.length==0) return lore.isEmpty()?null:lore.stream().map(Meta::component).toList();
                case "setLore": case "setLoreComponents": {
                    var result=new ArrayList<String>();
                    if (a[0]!=null) for(Object line:(List<?>)a[0])
                        result.add(Messages.json(line==null ? Component.empty() : Messages.component(line)));
                    lore=List.copyOf(result);
                    return null;
                }
                case "hasCustomModelData": return model!=null;
                case "getCustomModelData":
                    if (model==null) throw new IllegalStateException("Missing custom model data");
                    return model;
                case "setCustomModelData": model=(Integer)a[0];return null;
                case "hasDamage": return damage>0;
                case "getDamage": return damage;
                case "setDamage": damage=(int)a[0];return null;
                case "isUnbreakable": return unbreakable;
                case "setUnbreakable": unbreakable=(boolean)a[0];return null;
                case "addItemFlags": for(var flag:(ItemFlag[])a[0]) flags|=1<<flag.ordinal();return null;
                case "removeItemFlags": for(var flag:(ItemFlag[])a[0]) flags&=~(1<<flag.ordinal());return null;
                case "hasItemFlag": return (flags & (1<<((ItemFlag)a[0]).ordinal()))!=0;
                case "getItemFlags": {
                    var set=EnumSet.noneOf(ItemFlag.class);
                    for (var flag:ItemFlag.values()) if ((flags & (1<<flag.ordinal()))!=0) set.add(flag);
                    return Collections.unmodifiableSet(set);
                }
                default:
                    if (potion && m.getDeclaringClass()==PotionMeta.class) {
                        // Leave native potion data opaque until a plugin actually requests it.
                        if (potionData==null) potionData=new PotionItems(original.isEmpty() ?
                                PotionDetails.EMPTY : adapter.host.potionDetails(original));
                        return potionData.invoke(m.getName(),a);
                    }
                    return PluginAccess.fallback(target,m,a);
            }
        }
    }
    ItemMeta meta(String tag) { return meta(null,tag); }
    ItemMeta meta(Material type,String tag) {
        return new Meta(this,tag,tag.isEmpty()?ItemDetails.EMPTY:host.details(tag),PotionItems.supports(type)).view();
    }
    private Meta state(Object meta) {
        return meta!=null && Proxy.isProxyClass(meta.getClass()) && Proxy.getInvocationHandler(meta) instanceof Meta state &&
                state.adapter==this ? state : null;
    }
    private String encode(ItemMeta meta) {
        if (meta==null) return "";
        var state=state(meta);
        if (state==null) throw new IllegalArgumentException("Foreign item metadata");
        return state.encode();
    }
    String tag(ItemStack item) { return item.hasItemMeta()?encode(item.getItemMeta()):""; }
    private static Material type(Object value) { return value instanceof ItemStack item ? item.getType() : (Material)value; }
    private Object factory(Object target,Method m,Object[] a) throws Throwable {
        return switch(m.getName()) {
            case "getItemMeta" -> type(a[0]).isAir() ? null : meta(type(a[0]),"");
            case "equals" -> encode((ItemMeta)a[0]).equals(encode((ItemMeta)a[1]));
            case "isApplicable" -> {
                var state=state(a[0]);
                var material=type(a[1]);
                yield !material.isAir() && (a[0]==null || state!=null && (!state.potion || PotionItems.supports(material)));
            }
            case "asMetaFor" -> {
                var state=state(a[0]);
                if (state==null) throw new IllegalArgumentException("Foreign item metadata");
                var material=type(a[1]);
                yield material.isAir() ? null : state.copy(PotionItems.supports(material));
            }
            case "updateMaterial" -> a[1];
            case "getDefaultLeatherColor" -> Color.fromRGB(0xA06540);
            case "ensureServerConversions" -> ((ItemStack)a[0]).clone();
            default -> PluginAccess.fallback(target,m,a);
        };
    }
}

package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.lang.reflect.*;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Color;
import org.bukkit.Material;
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
        String name;
        List<String> lore;
        Integer model;
        int damage,flags;
        boolean unbreakable;
        Meta(ItemAdapter adapter,String original,ItemDetails initial) {
            this.adapter=adapter;
            this.original=original;
            this.initial=initial;
            name=initial.name();lore=initial.lore();model=initial.model();
            flags=initial.flags();damage=initial.damage();unbreakable=initial.unbreakable();
        }
        ItemMeta view() {
            return (ItemMeta)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{Damageable.class},this);
        }
        String encode() {
            var now=new ItemDetails(name,lore,model,damage,unbreakable,flags);
            return initial.equals(now) ? original : adapter.host.applyDetails(original,now);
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
                case "clone": {
                    var copy=new Meta(adapter,original,initial);
                    copy.name=name;copy.lore=lore;copy.model=model;copy.damage=damage;
                    copy.unbreakable=unbreakable;copy.flags=flags;
                    return copy.view();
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
                default: return PluginAccess.fallback(target,m,a);
            }
        }
    }
    ItemMeta meta(String tag) { return new Meta(this,tag,tag.isEmpty()?ItemDetails.EMPTY:host.details(tag)).view(); }
    private String encode(ItemMeta meta) {
        if (meta==null) return "";
        if (Proxy.isProxyClass(meta.getClass()) && Proxy.getInvocationHandler(meta) instanceof Meta state && state.adapter==this)
            return state.encode();
        throw new IllegalArgumentException("Foreign item metadata");
    }
    String tag(ItemStack item) { return item.hasItemMeta()?encode(item.getItemMeta()):""; }
    private static Material type(Object value) { return value instanceof ItemStack item ? item.getType() : (Material)value; }
    private Object factory(Object target,Method m,Object[] a) throws Throwable {
        return switch(m.getName()) {
            case "getItemMeta" -> type(a[0]).isAir() ? null : meta("");
            case "equals" -> encode((ItemMeta)a[0]).equals(encode((ItemMeta)a[1]));
            case "isApplicable" -> !type(a[1]).isAir() && (a[0]==null || Proxy.isProxyClass(a[0].getClass()) &&
                    Proxy.getInvocationHandler(a[0]) instanceof Meta state && state.adapter==this);
            case "asMetaFor" -> ((ItemMeta)a[0]).clone();
            case "updateMaterial" -> a[1];
            case "getDefaultLeatherColor" -> Color.fromRGB(0xA06540);
            case "ensureServerConversions" -> ((ItemStack)a[0]).clone();
            default -> PluginAccess.fallback(target,m,a);
        };
    }
}

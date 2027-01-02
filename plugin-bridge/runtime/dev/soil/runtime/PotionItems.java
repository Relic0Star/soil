package dev.soil.runtime;

import dev.soil.contract.Bridge.Effect;
import dev.soil.contract.Bridge.Host;
import dev.soil.contract.Bridge.PotionDetails;
import java.util.*;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.*;

/** Potion-specific fields of a detached 1.20.1 item. The host owns the native tag. */
final class PotionItems {
    // ItemStack.getDurability casts every meta to Damageable. A proxy implementing both
    // interfaces directly would have two incompatible covariant clone return types.
    public interface View extends PotionMeta,Damageable {
        @Override View clone();
    }
    static boolean supports(Material type) {
        return type==Material.POTION || type==Material.SPLASH_POTION ||
                type==Material.LINGERING_POTION || type==Material.TIPPED_ARROW;
    }

    private final PotionDetails initial;
    private PotionDetails current;
    PotionItems(PotionDetails initial) { this.initial=current=initial; }
    PotionItems copy() {
        var copy=new PotionItems(initial);
        copy.current=current; // Both records and their effect lists are immutable.
        return copy;
    }
    String encode(Host host,String tag) {
        return initial.equals(current) ? tag : host.applyPotionDetails(tag,current);
    }

    private static String key(PotionData data) {
        String name=switch (data.getType()) {
            case UNCRAFTABLE -> "empty";
            case JUMP -> "leaping";
            case SPEED -> "swiftness";
            case INSTANT_HEAL -> "healing";
            case INSTANT_DAMAGE -> "harming";
            case REGEN -> "regeneration";
            default -> data.getType().name().toLowerCase(Locale.ROOT);
        };
        return "minecraft:"+(data.isExtended() ? "long_" : data.isUpgraded() ? "strong_" : "")+name;
    }
    private static final class Bases {
        static final Map<String,PotionData> VALUES=new HashMap<>();
        static {
            for (var type:PotionType.values()) {
                add(new PotionData(type));
                if (type.isExtendable()) add(new PotionData(type,true,false));
                if (type.isUpgradeable()) add(new PotionData(type,false,true));
            }
        }
        private static void add(PotionData data) { VALUES.put(key(data),data); }
    }
    private static String canonical(String base) {
        if (base==null) return "minecraft:empty";
        return base.indexOf(':')<0 ? "minecraft:"+base : base;
    }
    private PotionData base() {
        var data=Bases.VALUES.get(canonical(current.base()));
        if (data==null) throw new UnsupportedOperationException("No Bukkit potion for "+current.base());
        return data;
    }
    private void base(PotionData data) {
        if (data==null) throw new IllegalArgumentException("Missing base potion data");
        String value=key(data);
        if (value.equals(canonical(initial.base()))) value=initial.base();
        else if (data.getType()==PotionType.UNCRAFTABLE) value=null;
        current=new PotionDetails(value,current.color(),current.effects());
    }
    private static PotionEffectType type(Effect value) {
        var key=NamespacedKey.fromString(value.key());
        var type=key==null ? null : PotionEffectType.getByKey(key);
        if (type==null) throw new UnsupportedOperationException("No Bukkit effect for "+value.key());
        return type;
    }
    private static PotionEffect effect(Effect value) {
        return new PotionEffect(type(value),value.duration(),value.amplifier(),value.ambient(),value.particles(),value.icon());
    }
    private int index(PotionEffectType type) {
        if (type==null) throw new IllegalArgumentException("Missing effect type");
        String key=type.getKey().toString();
        var effects=current.effects();
        for (int i=0;i<effects.size();i++) if (effects.get(i).key().equals(key)) return i;
        return -1;
    }
    private boolean edit(String method,Object[] args) {
        var effects=new ArrayList<>(current.effects());
        switch (method) {
            case "addCustomEffect" -> {
                var potion=(PotionEffect)args[0];
                if (potion==null) throw new IllegalArgumentException("Missing custom effect");
                int index=index(potion.getType());
                if (index>=0 && !(boolean)args[1]) return false;
                var value=new Effect(potion.getType().getKey().toString(),potion.getDuration(),potion.getAmplifier(),
                        potion.isAmbient(),potion.hasParticles(),potion.hasIcon());
                if (index<0) effects.add(value);
                else if (value.equals(effects.set(index,value))) return false;
            }
            case "removeCustomEffect" -> {
                int index=index((PotionEffectType)args[0]);
                if (index<0) return false;
                String key=effects.get(index).key();
                effects.removeIf(e->e.key().equals(key));
            }
            case "setMainEffect" -> {
                int index=index((PotionEffectType)args[0]);
                if (index<=0) return false;
                Collections.swap(effects,0,index);
            }
            case "clearCustomEffects" -> {
                if (effects.isEmpty()) return false;
                // Clearing the list must not silently erase unrepresentable Forge effects.
                effects.forEach(PotionItems::type);
                effects.clear();
            }
            default -> throw new UnsupportedOperationException("Unsupported potion edit "+method);
        }
        current=new PotionDetails(current.base(),current.color(),effects);
        return true;
    }
    Object invoke(String method,Object[] args) {
        return switch (method) {
            case "getBasePotionData" -> base();
            case "setBasePotionData" -> { base((PotionData)args[0]);yield null; }
            case "hasColor" -> current.color()!=null;
            case "getColor" -> {
                var rgb=current.color();
                if (rgb!=null && (rgb<0 || rgb>0xffffff))
                    throw new UnsupportedOperationException("Invalid potion RGB "+rgb);
                yield rgb==null ? null : Color.fromRGB(rgb);
            }
            case "setColor" -> {
                var color=(Color)args[0];
                current=new PotionDetails(current.base(),color==null ? null : color.asRGB(),current.effects());
                yield null;
            }
            case "hasCustomEffects" -> !current.effects().isEmpty();
            case "getCustomEffects" -> current.effects().stream().map(PotionItems::effect).toList();
            case "hasCustomEffect" -> index((PotionEffectType)args[0])>=0;
            default -> edit(method,args);
        };
    }
}

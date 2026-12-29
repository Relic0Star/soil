package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.util.*;
import org.bukkit.Color;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.potion.*;

/** Back the 1.20.1 API's numeric wrappers with this server's vanilla registry.
 * Forge-only effects are not converted or removed by Bukkit iteration. */
final class Effects extends PotionEffectType {
    private final EffectType entry;
    private final String legacyName;
    private Effects(EffectType value,String name) {
        super(value.id(),Objects.requireNonNull(NamespacedKey.fromString(value.key())));
        entry=value;
        legacyName=name;
    }
    static void initialize(List<EffectType> types) {
        if (types.isEmpty()) return;
        var names=new HashMap<Integer,String>();
        for (var field:PotionEffectType.class.getFields()) {
            if (field.getType()!=PotionEffectType.class) continue;
            try { names.put(((PotionEffectType)field.get(null)).getId(),field.getName()); }
            catch (IllegalAccessException impossible) { throw new IllegalStateException(impossible); }
        }
        for (var t:types) {
            String name=names.get(t.id());
            if (name==null || PotionEffectType.getById(t.id())!=null) continue;
            PotionEffectType.registerPotionEffectType(new Effects(t,name));
        }
    }
    @Override public String getName() { return legacyName; }
    @Override public double getDurationModifier() { return 1; }
    @Override public boolean isInstant() { return entry.instant(); }
    @Override public Color getColor() { return Color.fromRGB(entry.color()); }
    @Override public Category getEffectCategory() { return Category.valueOf(entry.category()); }
    @Override public String translationKey() { return entry.translation(); }
    @Override public Map<Attribute,AttributeModifier> getEffectAttributes() {
        throw new UnsupportedOperationException("Effect attribute queries");
    }
    @Override public double getAttributeModifierAmount(Attribute attribute,int amplifier) {
        throw new UnsupportedOperationException("Effect attribute queries");
    }
    private static boolean apply(Host host,UUID id,PotionEffect effect) {
        return host.addEffect(id,new Effect(effect.getType().getKey().toString(),effect.getDuration(),
                effect.getAmplifier(),effect.isAmbient(),effect.hasParticles(),effect.hasIcon()));
    }
    static Object invoke(Host host,UUID id,String method,Object[] args) {
        switch (method) {
            case "addPotionEffect": return apply(host,id,(PotionEffect)args[0]);
            case "addPotionEffects": {
                boolean all=true;
                for (var e:(Collection<?>)args[0]) all&=apply(host,id,(PotionEffect)e);
                return all;
            }
            case "removePotionEffect": {
                host.removeEffect(id,((PotionEffectType)args[0]).getKey().toString());
                return null;
            }
        }
        var result=new ArrayList<PotionEffect>();
        for (var e:host.effects(id)) {
            var type=PotionEffectType.getByKey(NamespacedKey.fromString(e.key()));
            if (type==null) continue;
            var entry=new PotionEffect(type,e.duration(),e.amplifier(),e.ambient(),e.particles(),e.icon());
            if (method.equals("getActivePotionEffects")) result.add(entry);
            else if (type.equals(args[0])) return method.equals("hasPotionEffect") ? Boolean.TRUE : entry;
        }
        if (method.equals("getActivePotionEffects")) return result;
        return method.equals("hasPotionEffect") ? Boolean.FALSE : null;
    }
}

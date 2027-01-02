package dev.soil.runtime;

import dev.soil.contract.Bridge.State;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Consumer;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

/** Parse and validate through the real Forge block registry. */
final class BlockAdapter {
    private final GameApi api;
    BlockAdapter(GameApi api) { this.api=api; }
    @SuppressWarnings("unchecked")
    BlockData create(Object[] args) {
        Material material=args[0] instanceof Material m ? m : null;
        String raw=args[0] instanceof String s ? s : args.length>1 && args[1] instanceof String s ? s : "";
        if (material!=null) {
            if (!material.isBlock()) throw new IllegalArgumentException("Not a block: "+material);
            if (!raw.isEmpty() && !raw.startsWith("[")) throw new IllegalArgumentException("Expected state properties");
            raw=material.getKey()+raw;
        }
        State state=api.host.state(raw);
        var result=new Data(state,properties(raw).keySet()).view();
        if (args.length>1 && args[1] instanceof Consumer<?> editor) ((Consumer<BlockData>)editor).accept(result);
        return result;
    }
    BlockData live(State state) { return new Data(state,null).view(); }
    private static String key(String serialized) {
        int index=serialized.indexOf('[');
        return index<0 ? serialized : serialized.substring(0,index);
    }
    private static Map<String,String> properties(String serialized) {
        var result=new LinkedHashMap<String,String>();
        int index=serialized.indexOf('[');
        if (index<0) return result;
        String values=serialized.substring(index+1,serialized.length()-1);
        if (values.isBlank()) return result;
        for(String pair:values.split(",")) {
            String[] parts=pair.split("=",2);
            result.put(parts[0].strip(),parts[1].strip());
        }
        return result;
    }
    private static String serialize(String key,Map<String,String> properties) {
        if (properties.isEmpty()) return key;
        var join=new StringJoiner(",","[","]");
        properties.forEach((k,v)->join.add(k+"="+v));
        return key+join;
    }
    private final class Data implements InvocationHandler {
        final State state;
        final String name;
        final Set<String> explicit;
        Data(State state,Set<String> explicit) {
            this.state=state;
            name=key(state.serialized());
            this.explicit=explicit==null?null:Set.copyOf(explicit);
        }
        BlockData view() {
            return (BlockData)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{BlockData.class},this);
        }
        String partial() {
            if (explicit==null) return state.serialized();
            var properties=properties(state.serialized());
            properties.keySet().retainAll(explicit);
            return serialize(name,properties);
        }
        public Object invoke(Object target,Method m,Object[] a) throws Throwable {
            switch(m.getName()) {
                case "getMaterial": case "getPlacementMaterial": return api.material(name);
                case "getAsString": return a!=null && a.length>0 && (boolean)a[0] ? partial() : state.serialized();
                case "clone": return new Data(state,explicit).view();
                case "getLightEmission": return state.light();
                case "isOccluding": return state.occluding();
                case "requiresCorrectToolForDrops": return state.correctTool();
                case "isRandomlyTicked": return state.ticking();
                case "toString": return state.serialized();
                case "equals": return a[0] instanceof BlockData other && state.serialized().equals(other.getAsString());
                case "hashCode": return state.serialized().hashCode();
                case "merge": case "matches": {
                    boolean merge=m.getName().equals("merge");
                    String other=((BlockData)a[0]).getAsString(true);
                    if (!name.equals(key(other))) {
                        if (merge) throw new IllegalArgumentException("Different block types");
                        return false;
                    }
                    var combined=properties(state.serialized());
                    var input=properties(other);
                    if (!merge) return combined.entrySet().containsAll(input.entrySet());
                    combined.putAll(input);
                    return live(api.host.state(serialize(name,combined)));
                }
                default: return PluginAccess.fallback(target,m,a==null ? new Object[0] : a);
            }
        }
    }
}

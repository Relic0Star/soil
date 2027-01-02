package dev.soil.runtime;

import com.destroystokyo.paper.profile.*;
import java.util.*;
import net.kyori.adventure.text.Component;
import org.bukkit.profile.PlayerTextures;

/** Local game profile metadata. No network requests or authentication take place here. */
final class Profiles {
    private Profiles() {}
    static PlayerProfile create(UUID uuid,String playerName) {
        if (uuid==null && (playerName==null || playerName.isBlank())) throw new IllegalArgumentException("Empty player profile");
        var properties=new LinkedHashSet<ProfileProperty>();
        return PluginAccess.proxy(PlayerProfile.class,"SoilProfile{"+playerName+"}",(target,m,args)->{
            var self=(PlayerProfile)target;
            switch(m.getName()) {
                case "getName": return playerName;
                case "getUniqueId": case "getId": return uuid;
                case "isComplete": return uuid!=null && playerName!=null && !playerName.isBlank();
                case "getProperties": return properties;
                case "hasProperty": return properties.stream().anyMatch(p->p.getName().equals(args[0]));
                case "setProperty": {
                    var p=(ProfileProperty)args[0];
                    properties.removeIf(other->p.getName().equals(other.getName()));
                    properties.add(p);
                    return null;
                }
                case "setProperties":
                    for(Object p:(Collection<?>)args[0]) self.setProperty((ProfileProperty)p);
                    return null;
                case "clearProperties": properties.clear();return null;
                case "removeProperty":
                    if (args[0] instanceof ProfileProperty p) return properties.remove(p);
                    return properties.removeIf(p->p.getName().equals(args[0]));
                case "clone": {
                    var result=create(uuid,playerName);
                    result.setProperties(properties);
                    return result;
                }
                case "hasTextures": return self.hasProperty("textures");
                default: return PluginAccess.fallback(target,m,args);
            }
        });
    }
}

package dev.soil.runtime;

import dev.soil.contract.Bridge.User;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.OfflinePlayer;

/** Snapshot identity after disconnect. Never resolve a name via a remote provider on a tick thread. */
final class OfflineDirectory {
    private record Seen(String name,long first,long login,long last,boolean op) {}
    private final Map<UUID,Seen> seen=new ConcurrentHashMap<>();
    private final Map<String,UUID> names=new ConcurrentHashMap<>();
    private final GameApi api;
    OfflineDirectory(GameApi api) { this.api=api; }
    void seen(User user) {
        long now=System.currentTimeMillis();
        var old=seen.get(user.id());
        if (old!=null) names.remove(Descriptor.key(old.name()),user.id());
        names.put(Descriptor.key(user.name()),user.id());
        seen.put(user.id(),new Seen(user.name(),old==null ? now : old.first(),now,now,user.op()));
    }
    void left(UUID id) {
        seen.computeIfPresent(id,(key,p)->new Seen(p.name,p.first,p.login,System.currentTimeMillis(),p.op));
    }
    UUID uuid(String name) { return names.get(Descriptor.key(name)); }
    OfflinePlayer[] all() { return seen.keySet().stream().map(id->lookup(id,true)).toArray(OfflinePlayer[]::new); }
    OfflinePlayer lookup(Object key,boolean cachedOnly) {
        UUID found=key instanceof UUID uid ? uid : uuid((String)key);
        if (cachedOnly && (found==null || !seen.containsKey(found))) return null;
        if (found==null) {
            if (api.info.online()) throw new IllegalArgumentException("Unknown online-mode profile "+key);
            found=UUID.nameUUIDFromBytes(("OfflinePlayer:"+key).getBytes(StandardCharsets.UTF_8));
        }
        UUID id=found;
        var connected=api.current(id);
        if (connected!=null) return connected;
        String hint=key instanceof String name ? name : null;
        return PluginAccess.proxy(OfflinePlayer.class,"OfflinePlayer{"+id+"}",(target,m,a)->{
            var meta=seen.get(id);
            String name=meta==null ? hint : meta.name;
            return switch(m.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> name;
                case "hasPlayedBefore" -> meta!=null;
                case "getFirstPlayed" -> meta==null ? 0L : meta.first;
                case "getLastLogin" -> meta==null ? 0L : meta.login;
                case "getLastPlayed","getLastSeen" -> meta==null ? 0L : meta.last;
                case "getPlayer" -> api.current(id);
                case "isOnline","isConnected" -> api.current(id)!=null;
                case "getPlayerProfile" -> Profiles.create(id,name);
                case "isOp" -> meta!=null && meta.op;
                case "serialize" -> Map.of("UUID",id.toString());
                default -> PluginAccess.fallback(target,m,a);
            };
        });
    }
}

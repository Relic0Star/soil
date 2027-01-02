package dev.soil.forge;

import dev.soil.api.Soil.Decision;
import dev.soil.api.Soil.PermissionKind;
import dev.soil.api.Soil.PermissionLink;
import dev.soil.contract.Bridge;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.server.permission.PermissionAPI;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;
import net.minecraftforge.server.permission.handler.*;
import net.minecraftforge.server.permission.nodes.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Integrates via Forge's public gather events. Never replaces a configured handler. */
final class ForgePermissions {
    private static final Logger LOG=LoggerFactory.getLogger("SoilPermissions");
    private static final ResourceLocation ID=Objects.requireNonNull(ResourceLocation.tryParse("soilplugins:bridge"));
    private static final String PREFIX="soilplugins.bukkit.";
    private final Map<String,String> toForge=new HashMap<>(), toBukkit=new HashMap<>();
    private final Map<String,PermissionNode<Boolean>> nodes=new HashMap<>();
    private final Set<String> checking=new HashSet<>();
    private volatile ForgeHost host;
    private volatile Bridge runtime;
    private boolean active;
    private volatile Set<String> registered=Set.of();
    private List<PermissionLink> links=List.of();
    void start(ForgeHost host,Bridge runtime) throws IOException {
        this.host=host;
        this.runtime=runtime;
        Path routes=host.root().resolve("config/soil-permissions.properties");
        if (!Files.exists(routes,LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isRegularFile(routes,LinkOption.NOFOLLOW_LINKS) || Files.size(routes)>262144)
            throw new IOException("Invalid permission mapping file");
        for(String raw:Files.readAllLines(routes)) {
            var line=raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            var sides=line.split("=",-1);
            if (sides.length!=2) throw new IOException("Expected plugin.permission=mod.permission");
            String bukkit=sides[0].strip(),forge=sides[1].strip();
            if (!valid(bukkit) || !valid(forge) || bukkit.equals(forge) || toBukkit.containsKey(bukkit) ||
                    toForge.containsKey(forge) || toBukkit.containsKey(forge) || toForge.containsKey(bukkit))
                throw new IOException("Invalid or ambiguous permission mapping: "+line);
            toForge.put(bukkit,forge);
            toBukkit.put(forge,bukkit);
        }
    }
    private static boolean valid(String node) {
        return node.matches("[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+") && !node.startsWith("soilplugins.") &&
                !node.equals("soil.plugins") && !node.startsWith("bukkit.") && node.length()<=192;
    }
    void stop() {
        active=false;
        runtime=null;
        host=null;
        registered=Set.of();
        links=List.of();
        nodes.clear();
        toBukkit.clear();
        toForge.clear();
        checking.clear();
    }
    void gatherHandler(PermissionGatherEvent.Handler event) {
        event.addPermissionHandler(ID,Handler::new);
    }
    void gatherNodes(PermissionGatherEvent.Nodes event) {
        var api=runtime;
        if (api==null) return;
        var existing=new HashSet<String>();
        for (var node:event.getNodes()) existing.add(node.getNodeName());
        for (String name:api.declaredPermissions()) {
            if (!valid(name) || !existing.add(PREFIX+name)) continue;
            var node=new PermissionNode<>("soilplugins","bukkit."+name,PermissionTypes.BOOLEAN,
                    (player,id,ctx)->exported(player,id,name));
            event.addNodes(node);
        }
    }
    private boolean exported(ServerPlayer player,UUID id,String node) {
        var instance=host;
        var api=runtime;
        if (instance==null || api==null || !instance.primary() || id==null) return false;
        if (player!=null && (!id.equals(player.getUUID()) || !instance.exportedPermissionSubject(player))) return false;
        var listener=player==null ? null : player.connection;
        return api.pluginPermission(id,node) && host==instance && (player==null ||
                id.equals(player.getUUID()) && player.connection==listener && instance.exportedPermissionSubject(player));
    }
    @SuppressWarnings("unchecked")
    void initialized() {
        for(var node:PermissionAPI.getRegisteredNodes()) {
            if (toForge.containsKey(node.getNodeName().toLowerCase(Locale.ROOT)))
                throw new IllegalStateException("Mapping shadows native node "+node.getNodeName());
            if (node.getType()!=PermissionTypes.BOOLEAN || node.getDynamics().length!=0) continue;
            String name=node.getNodeName().toLowerCase(Locale.ROOT);
            if (nodes.putIfAbsent(name,(PermissionNode<Boolean>)node)!=null)
                throw new IllegalStateException("Duplicate boolean permission "+name);
        }
        var snapshot=new HashSet<>(nodes.keySet());
        for (var name:nodes.keySet()) snapshot.add(canonical(name));
        snapshot.addAll(toForge.keySet());
        registered=Set.copyOf(snapshot);
        var view=new ArrayList<PermissionLink>();
        nodes.forEach((name,node)->{
            var kind=name.startsWith(PREFIX) ? PermissionKind.EXPORTED :
                    toBukkit.containsKey(name) ? PermissionKind.MAPPED : PermissionKind.NATIVE;
            view.add(new PermissionLink(canonical(name),node.getNodeName(),kind));
        });
        toForge.forEach((name,target)->{
            if (!nodes.containsKey(target)) view.add(new PermissionLink(name,target,PermissionKind.UNRESOLVED));
        });
        view.sort(Comparator.comparing(PermissionLink::plugin).thenComparing(PermissionLink::forge));
        links=List.copyOf(view);
        active=true;
        for(var alias:toForge.entrySet()) {
            if (!nodes.containsKey(alias.getValue()))
                LOG.warn("Permission mapping {} -> {} cannot be resolved and will deny access",alias.getKey(),alias.getValue());
        }
        LOG.info("Active Forge permission handler {} with {} scalar boolean nodes and {} mappings",
                PermissionAPI.getActivePermissionHandler(),nodes.size(),toForge.size());
    }
    List<PermissionLink> links() { return links; }
    String mapped(String key) { return toForge.get(key); }
    String canonical(String node) {
        if (node.startsWith(PREFIX)) return node.substring(PREFIX.length());
        return toBukkit.getOrDefault(node,node);
    }
    private PermissionNode<Boolean> node(String key) {
        var direct=nodes.get(toForge.getOrDefault(key,key));
        if (direct!=null || toForge.containsKey(key)) return direct;
        return nodes.get(PREFIX+key);
    }
    boolean defined(String key) { return registered.contains(key); }
    boolean nativeRoute(String key) { return toForge.containsKey(key) || nodes.containsKey(key); }
    String target(String key) {
        var node=node(canonical(key));
        if (node!=null) return node.getNodeName();
        String configured=toForge.get(key);
        return configured==null ? "-" : "unresolved("+configured+")";
    }
    String handler() { return active ? PermissionAPI.getActivePermissionHandler().toString() : "initializing"; }
    Decision resolve(UUID player,String key) {
        if (!active) return toForge.containsKey(key) ? Decision.DENY : Decision.UNSET;
        var node=node(key);
        if (node==null) return toForge.containsKey(key) ? Decision.DENY : Decision.UNSET;
        var serverPlayer=host.find(player);
        if (serverPlayer==null) return Decision.DENY;
        String guard=player+"/"+node.getNodeName();
        if (!checking.add(guard)) return Decision.DENY;
        try {
            return Boolean.TRUE.equals(PermissionAPI.getPermission(serverPlayer,node)) ? Decision.ALLOW : Decision.DENY;
        } catch (RuntimeException | LinkageError failure) {
            LOG.error("Forge permission query failed for {}",node.getNodeName(),failure);
            return Decision.DENY;
        } finally { checking.remove(guard); }
    }
    private final class Handler implements IPermissionHandler {
        private final DefaultPermissionHandler defaults;
        Handler(Collection<PermissionNode<?>> nodes) { defaults=new DefaultPermissionHandler(nodes); }
        public ResourceLocation getIdentifier() { return ID; }
        public Set<PermissionNode<?>> getRegisteredNodes() { return defaults.getRegisteredNodes(); }
        private boolean nativeBoolean(PermissionNode<?> node) {
            // Exported nodes have their own resolver. Recheck that the declaring plugin
            // is still enabled before consulting even an explicit grant.
            return node.getType()==PermissionTypes.BOOLEAN && node.getDynamics().length==0 &&
                    !node.getNodeName().startsWith(PREFIX);
        }
        private boolean current(ForgeHost instance,ServerPlayer player) {
            // A Forge fake player has no login. Never lend it a real player's attachment.
            return player instanceof FakePlayer ? instance.find(player.getUUID())==null : instance.nativePermissionSubject(player);
        }
        private Decision query(UUID id,PermissionNode<?> node) {
            var instance=host;
            var api=runtime;
            if (api==null || instance==null || !instance.primary() || id==null) return Decision.DENY;
            return api.explicitPermission(id,canonical(node.getNodeName().toLowerCase(Locale.ROOT)));
        }
        @SuppressWarnings("unchecked")
        public <T> T getPermission(ServerPlayer p,PermissionNode<T> node,PermissionDynamicContext<?>... context) {
            if (!nativeBoolean(node)) return defaults.getPermission(p,node,context);
            var instance=host;
            if (instance==null || !instance.primary() || !current(instance,p)) return (T)Boolean.FALSE;
            var id=p.getUUID();
            var listener=p.connection;
            var decision=query(id,node);
            boolean allowed=decision==Decision.UNSET ? Boolean.TRUE.equals(defaults.getPermission(p,node,context)) :
                    decision==Decision.ALLOW;
            return (T)Boolean.valueOf(allowed && host==instance && id.equals(p.getUUID()) &&
                    listener==p.connection && current(instance,p));
        }
        @SuppressWarnings("unchecked")
        public <T> T getOfflinePermission(UUID id,PermissionNode<T> node,PermissionDynamicContext<?>... context) {
            if (!nativeBoolean(node)) return defaults.getOfflinePermission(id,node,context);
            var decision=query(id,node);
            return decision==Decision.UNSET ? defaults.getOfflinePermission(id,node,context) :
                    (T)Boolean.valueOf(decision==Decision.ALLOW);
        }
    }
}

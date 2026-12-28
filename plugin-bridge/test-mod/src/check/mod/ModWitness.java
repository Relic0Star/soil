package check.mod;

import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.*;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.server.permission.PermissionAPI;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.server.permission.handler.*;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;
import net.minecraftforge.server.permission.nodes.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod("soilcheck")
public final class ModWitness {
    private static final Logger LOG=LoggerFactory.getLogger("SoilCheck");
    private static final PermissionNode<Boolean> BUILD=node("build",false);
    private static final PermissionNode<Boolean> GRANTED=node("granted",true);
    private static final PermissionNode<Boolean> DENIED=node("denied",true);
    private static final PermissionNode<Integer> LIMIT=new PermissionNode<>("soilcheck","limit",PermissionTypes.INTEGER,(p,id,c)->37);
    private static final PermissionDynamicContextKey<String> WORLD=
            new PermissionDynamicContextKey<>(String.class,"level",value->value);
    private static final PermissionNode<Boolean> DYNAMIC=new PermissionNode<>("soilcheck","dynamic",PermissionTypes.BOOLEAN,
            (p,id,contexts)->contexts.length==1 && "allowed".equals(contexts[0].getValue()),WORLD);
    private static final ResourceLocation EXTERNAL=Objects.requireNonNull(ResourceLocation.tryParse("soilcheck:external"));
    private static final class External implements IPermissionHandler {
        private final DefaultPermissionHandler defaults;
        private External(Collection<PermissionNode<?>> all) { defaults=new DefaultPermissionHandler(all); }
        public ResourceLocation getIdentifier() { return EXTERNAL; }
        public Set<PermissionNode<?>> getRegisteredNodes() { return defaults.getRegisteredNodes(); }
        @SuppressWarnings("unchecked")
        public <T> T getPermission(ServerPlayer p,PermissionNode<T> node,PermissionDynamicContext<?>... ctx) {
            return node==BUILD ? (T)Boolean.TRUE : defaults.getPermission(p,node,ctx);
        }
        public <T> T getOfflinePermission(UUID id,PermissionNode<T> node,PermissionDynamicContext<?>... ctx) {
            return defaults.getOfflinePermission(id,node,ctx);
        }
    }
    private Soil.Endpoint endpoint;
    private MinecraftServer server;
    public ModWitness() { MinecraftForge.EVENT_BUS.register(this); }
    private static PermissionNode<Boolean> node(String name,boolean value) {
        return new PermissionNode<>("soilcheck",name,PermissionTypes.BOOLEAN,(p,id,c)->value);
    }
    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static String text(byte[] data) { return new String(data,StandardCharsets.UTF_8); }
    @SubscribeEvent public void handler(PermissionGatherEvent.Handler event) { event.addPermissionHandler(EXTERNAL,External::new); }
    @SubscribeEvent public void nodes(PermissionGatherEvent.Nodes event) { event.addNodes(BUILD,GRANTED,DENIED,LIMIT,DYNAMIC); }
    @SubscribeEvent public void starting(ServerStartingEvent event) {
        server=event.getServer();
        endpoint=Soil.mod("soilcheck");
        endpoint.listen("echo",(sender,data)->{
            if (!sender.equals("plugin:soilinterop") || !server.isSameThread()) throw new AssertionError("Plugin sender");
            return bytes("mod:"+text(data));
        });
        endpoint.listen("alias",(sender,data)->{
            var player=Objects.requireNonNull(server.getPlayerList().getPlayer(UUID.fromString(text(data))));
            return bytes("forge="+PermissionAPI.getPermission(player,GRANTED));
        });
        endpoint.listen("check",(sender,data)->{
            var player=Objects.requireNonNull(server.getPlayerList().getPlayer(UUID.fromString(text(data))));
            if (!PermissionAPI.getPermission(player,DYNAMIC,WORLD.createContext("allowed")) ||
                    PermissionAPI.getPermission(player,DYNAMIC,WORLD.createContext("blocked")) ||
                    PermissionAPI.getOfflinePermission(new UUID(0,77),LIMIT)!=37)
                throw new AssertionError("Dynamic contexts or offline integer permission changed");
            LOG.info("WITNESS dynamic context and offline integer intact");
            var exported=PermissionAPI.getRegisteredNodes().stream()
                    .filter(n->n.getNodeName().equals("soilplugins.bukkit.soilcheck.exported")).findFirst().orElseThrow();
            return bytes("forge="+PermissionAPI.getPermission(player,BUILD)+","+PermissionAPI.getPermission(player,DENIED)+","+
                    PermissionAPI.getPermission(player,exported)+" limit="+PermissionAPI.getPermission(player,LIMIT));
        });
    }
    @SubscribeEvent public void started(ServerStartedEvent event) {
        endpoint.request("plugin:soilinterop/reply",bytes("ready")).whenComplete((data,error)->{
            if (error!=null) LOG.error("WITNESS failed reply",error);
            else LOG.info("WITNESS mod-to-plugin {} primary={}",text(data),server.isSameThread());
        });
    }
    @SubscribeEvent public void stopped(ServerStoppedEvent event) { endpoint=null;server=null; }
}

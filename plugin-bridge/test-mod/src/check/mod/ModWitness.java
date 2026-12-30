package check.mod;

import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ICapabilitySerializable;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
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
    @SuppressWarnings({"removal","deprecation"})
    public ModWitness() {
        MinecraftForge.EVENT_BUS.register(this);
        if (!Boolean.getBoolean("soilcheck.registry")) return;
        var bus=net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();
        var items=DeferredRegister.create(ForgeRegistries.ITEMS,"soilcheck");
        items.register("gear",()->new Item(new Item.Properties()));
        items.register(bus);
        var blocks=DeferredRegister.create(ForgeRegistries.BLOCKS,"soilcheck");
        blocks.register("probe_block",()->new Block(BlockBehaviour.Properties.of()));
        blocks.register(bus);
        MinecraftForge.EVENT_BUS.addGenericListener(ItemStack.class,this::attach);
    }
    private void attach(AttachCapabilitiesEvent<ItemStack> event) {
        if (event.getObject().getItem()!=Items.BRICK && event.getObject().getItem()!=Items.GRANITE) return;
        event.addCapability(Objects.requireNonNull(ResourceLocation.tryParse("soilcheck:probe")),
                new ICapabilitySerializable<CompoundTag>() {
                    private int value=17;
                    @Override public <T> LazyOptional<T> getCapability(Capability<T> capability,Direction side) {
                        return LazyOptional.empty();
                    }
                    @Override public CompoundTag serializeNBT() {
                        var tag=new CompoundTag();
                        tag.putInt("value",value);
                        return tag;
                    }
                    @Override public void deserializeNBT(CompoundTag tag) { value=tag.getInt("value"); }
                });
    }
    private static PermissionNode<Boolean> node(String name,boolean value) {
        return new PermissionNode<>("soilcheck",name,PermissionTypes.BOOLEAN,(p,id,c)->value);
    }
    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static String text(byte[] data) { return new String(data,StandardCharsets.UTF_8); }
    @SubscribeEvent public void handler(PermissionGatherEvent.Handler event) { event.addPermissionHandler(EXTERNAL,External::new); }
    @SubscribeEvent public void nodes(PermissionGatherEvent.Nodes event) { event.addNodes(BUILD,GRANTED,DENIED,LIMIT,DYNAMIC); }
    private static boolean exported(net.minecraft.server.level.ServerPlayer player,String name) {
        var node=PermissionAPI.getRegisteredNodes().stream()
                .filter(n->n.getNodeName().equals("soilplugins.bukkit."+name)).findFirst().orElseThrow();
        return Boolean.TRUE.equals(PermissionAPI.getPermission(player,node));
    }
    @SubscribeEvent public void earlier(net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickBlock e) {
        if (!Boolean.getBoolean("soilcheck.clicks") || e.getItemStack().getItem()!=Items.GLASS) return;
        var pos=e.getPos();
        if (pos.getX()!=10 || pos.getY()!=63 || pos.getZ()!=-1) return;
        e.setUseItem(net.minecraftforge.eventbus.api.Event.Result.DENY);
        LOG.info("SOIL_CLICK_FORGE_DENY");
    }
    @SubscribeEvent public void starting(ServerStartingEvent event) {
        server=event.getServer();
        endpoint=Soil.mod("soilcheck");
        if (Boolean.getBoolean("soilcheck.clicks")) endpoint.denyBlockClicksWhen(click->{
            if (!click.block().equals("soilcheck:probe_block")) return false;
            if (!server.isSameThread() || !click.nativeOnly() || !click.rightClick() || click.offHand()
                    || server.getPlayerList().getPlayer(click.player())==null
                    || !click.world().equals("minecraft:overworld") || !click.item().equals("minecraft:glass")
                    || click.amount()!=6 || !click.face().equals("UP") || click.x()!=7 || click.y()!=63 || click.z()!=-2)
                throw new AssertionError("Incorrect native click context");
            LOG.info("SOIL_CLICK_MOD_DENY");
            return true;
        });
        endpoint.listen("echo",(sender,data)->{
            if (!sender.equals("plugin:soilinterop") || !server.isSameThread()) throw new AssertionError("Plugin sender");
            return bytes("mod:"+text(data));
        });
        if (Boolean.getBoolean("soilcheck.registry")) endpoint.listen("fresh",(sender,data)->{
            if (!sender.equals("plugin:soilinterop") || !server.isSameThread()) throw new AssertionError("Wrong caller");
            var player=Objects.requireNonNull(server.getPlayerList().getPlayer(UUID.fromString(text(data))));
            var stack=new ItemStack(Items.BRICK,6);
            // Pass the fresh stack directly to the plugin in this tick. Saving before
            // first access can omit a lazy capability provider on Forge 47.4.32.
            player.getInventory().setItem(7,stack);
            var feather=new ItemStack(Items.FEATHER,4);
            var list=new net.minecraft.nbt.ListTag();
            list.add(net.minecraft.nbt.DoubleTag.valueOf(3.0));
            list.add(net.minecraft.nbt.DoubleTag.valueOf(Double.NEGATIVE_INFINITY));
            feather.getOrCreateTag().put("samples",list);
            feather.getOrCreateTag().putDouble("probe",Double.NaN);
            player.getInventory().setItem(6,feather);
            return bytes("installed");
        });
        if (Boolean.getBoolean("soilcheck.registry")) endpoint.listen("persist",(sender,data)->{
            if (!sender.equals("plugin:soilinterop") || !server.isSameThread()) throw new AssertionError("Wrong caller");
            var player=Objects.requireNonNull(server.getPlayerList().getPlayer(UUID.fromString(text(data))));
            var inventory=player.getInventory();
            var stack=inventory.getItem(7);
            var state=stack.save(new CompoundTag());
            var probe=state.getCompound("ForgeCaps").getCompound("soilcheck:probe");
            if (stack.getItem()!=Items.BRICK || probe.getInt("value")!=17)
                throw new AssertionError("Uninitialized fresh stack");
            // Saving and restoring the default value does not prove deserialization.
            probe.putInt("value",913);
            inventory.setItem(7,ItemStack.of(state));
            return bytes("marked");
        });
        endpoint.listen("alias",(sender,data)->{
            var player=Objects.requireNonNull(server.getPlayerList().getPlayer(UUID.fromString(text(data))));
            boolean original=PermissionAPI.getPermission(player,GRANTED);
            if (exported(player,"soil.mapped")!=original || exported(player,"soilcheck.granted")!=original)
                throw new AssertionError("Exported alias disagrees with native node");
            return bytes("forge="+original);
        });
        endpoint.listen("check",(sender,data)->{
            var player=Objects.requireNonNull(server.getPlayerList().getPlayer(UUID.fromString(text(data))));
            if (!PermissionAPI.getPermission(player,DYNAMIC,WORLD.createContext("allowed")) ||
                    PermissionAPI.getPermission(player,DYNAMIC,WORLD.createContext("blocked")) ||
                    PermissionAPI.getOfflinePermission(new UUID(0,77),LIMIT)!=37)
                throw new AssertionError("Dynamic contexts or offline integer permission changed");
            if (exported(player,"soil.missing")) throw new AssertionError("Export allowed unresolved permission mapping");
            boolean original=PermissionAPI.getPermission(player,GRANTED);
            if (exported(player,"soil.mapped")!=original || exported(player,"soilcheck.granted")!=original)
                throw new AssertionError("Exported declaration disagrees with native grant");
            LOG.info("WITNESS exports follow native and unresolved mappings");
            LOG.info("WITNESS dynamic context and offline integer intact");
            var exported=PermissionAPI.getRegisteredNodes().stream()
                    .filter(n->n.getNodeName().equals("soilplugins.bukkit.soilcheck.exported")).findFirst().orElseThrow();
            return bytes("forge="+PermissionAPI.getPermission(player,BUILD)+","+PermissionAPI.getPermission(player,DENIED)+","+
                    PermissionAPI.getPermission(player,exported)+" limit="+PermissionAPI.getPermission(player,LIMIT));
        });
    }
    @SubscribeEvent public void started(ServerStartedEvent event) {
        if (!endpoint.channels().contains(new Soil.Channel("plugin:soilinterop/reply",false)) ||
                !endpoint.permissionLinks().contains(new Soil.PermissionLink("soilcheck.exported",
                        "soilplugins.bukkit.soilcheck.exported",Soil.PermissionKind.EXPORTED)))
            throw new AssertionError("Missing plugin routes");
        LOG.info("WITNESS discovered plugin channel and exported node");
        endpoint.request("plugin:soilinterop/reply",bytes("ready")).whenComplete((data,error)->{
            if (error!=null) LOG.error("WITNESS failed reply",error);
            else LOG.info("WITNESS mod-to-plugin {} primary={}",text(data),server.isSameThread());
        });
    }
    @SubscribeEvent public void stopped(ServerStoppedEvent event) { endpoint=null;server=null; }
}

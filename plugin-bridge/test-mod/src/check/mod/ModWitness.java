package check.mod;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.portal.PortalInfo;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ICapabilitySerializable;
import net.minecraftforge.common.util.ITeleporter;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.*;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.server.permission.PermissionAPI;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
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
    private boolean firstAudienceExit;
    private static final String AUDIENCE_LINE="soilhello redirected";
    private ParseResults<CommandSourceStack> audienceCommand;
    private static final UUID DIMENSION_TESTER=UUID.fromString("5bdfd81d-9077-31af-9659-2b9583d43cf0");
    private static final Vec3 DIMENSION_HOME=new Vec3(7.5,64,0.5);
    private ServerGamePacketListenerImpl dimensionConnection;
    private ServerPlayer permissionPlayer;
    private boolean permissionLeft;
    private record HopperArm(ServerGamePacketListenerImpl connection,String owner) {}
    private HopperArm hopperArmed;
    private EntityUseWitness entityWitness;
    private boolean teleporterUsed;
    @SuppressWarnings({"removal","deprecation"})
    public ModWitness() {
        MinecraftForge.EVENT_BUS.register(this);
        if (Boolean.getBoolean("soilcheck.clicks")) {
            MinecraftForge.EVENT_BUS.register(new MenuReentry());
            entityWitness=new EntityUseWitness(player->fixturePlayer(player,GameType.SURVIVAL));
            MinecraftForge.EVENT_BUS.register(entityWitness);
            MinecraftForge.EVENT_BUS.addGenericListener(ItemStack.class,this::attachMenuCount);
        }
        if (!Boolean.getBoolean("soilcheck.registry")) return;
        var bus=net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();
        var items=DeferredRegister.create(ForgeRegistries.ITEMS,"soilcheck");
        items.register("gear",()->Boolean.getBoolean("soilcheck.clicks") ? new HeldGear() : new Item(new Item.Properties()));
        items.register(bus);
        var blocks=DeferredRegister.create(ForgeRegistries.BLOCKS,"soilcheck");
        blocks.register("probe_block",()->new Block(BlockBehaviour.Properties.of()));
        blocks.register(bus);
        MinecraftForge.EVENT_BUS.addGenericListener(ItemStack.class,this::attach);
    }
    private void attach(AttachCapabilitiesEvent<ItemStack> event) {
        if (event.getObject().getItem()!=Items.BRICK && event.getObject().getItem()!=Items.GRANITE) return;
        addProbe(event);
    }
    private record InventoryWrite(ServerPlayer player,net.minecraft.world.inventory.ChestMenu menu,ItemStack marker,ItemStack first) {}
    private InventoryWrite pendingWrite;
    private int menuWriteProbes;
    private void attachMenuCount(AttachCapabilitiesEvent<ItemStack> event) {
        var item=event.getObject();
        if (item.getItem()==Items.GLOWSTONE_DUST && item.getCount()==11 && server!=null && server.isSameThread()) {
            var write=pendingWrite;
            if (write!=null && write.player().containerMenu==write.menu() &&
                    write.player().getInventory().isEmpty() && write.menu().getCarried().isEmpty()) {
                write.player().getInventory().setItem(0,write.marker());
                LOG.info("SOIL_INVENTORY_WRITE_CALLBACK");
            }
        }
        // Only the later slot's reconstruction gains a capability. Its initial conversion must succeed.
        if (item.getItem()==Items.COPPER_INGOT && item.getCount()==11 && server!=null && server.isSameThread() &&
                pendingWrite!=null && pendingWrite.player().containerMenu==pendingWrite.menu() && ++menuWriteProbes==2) {
            addProbe(event);
            LOG.info("SOIL_MENU_WRITE_CALLBACK");
        }
        if (item.getItem()==Items.AMETHYST_SHARD && item.getCount()==7 && server!=null && server.isSameThread() &&
                pendingWrite!=null && pendingWrite.player().containerMenu==pendingWrite.menu() && menuWriteProbes==2) {
            var inv=pendingWrite.player().getInventory();
            var top=pendingWrite.menu().getContainer();
            if (inv.getItem(1).isEmpty() && top.getItem(0)==pendingWrite.first() && top.getItem(0).getCount()==6) {
                inv.setItem(1,top.removeItemNoUpdate(0));
                LOG.info("SOIL_MENU_SILENT_MOVE");
            }
        }
        if (item.getItem()==Items.CLOCK && item.getCount()==13 && server!=null && server.isSameThread() &&
                pendingWrite!=null && pendingWrite.player().containerMenu==pendingWrite.menu() &&
                pendingWrite.menu().getCarried().isEmpty() && pendingWrite.player().getInventory().getItem(1)==pendingWrite.first()) {
            pendingWrite.menu().setCarried(pendingWrite.player().getInventory().removeItemNoUpdate(1));
            LOG.info("SOIL_MENU_CURSOR_MOVE");
        }
        if (item.getItem()==Items.HEART_OF_THE_SEA && item.getCount()==1 ||
                item.getItem()==Items.PHANTOM_MEMBRANE && item.getCount()==64) addProbe(event);
    }
    private static void checkMenuCount(Item item,int count) {
        var restricted=new ItemStack(item,count);
        var none=(net.minecraftforge.common.capabilities.CapabilityDispatcher)null;
        if (restricted.areCapsCompatible(none) || !new ItemStack(item,2).areCapsCompatible(none) ||
                restricted.save(new CompoundTag()).getCompound("ForgeCaps").getCompound("soilcheck:probe").getInt("value")!=17)
            throw new AssertionError("Missing menu capability for "+count+" "+item);
    }
    private boolean dimensionFixture(ServerPlayer player) {
        return fixturePlayer(player,GameType.CREATIVE);
    }
    private boolean fixturePlayer(ServerPlayer player,GameType mode) {
        return server!=null && server.isSameThread() && server.isDedicatedServer() && !server.usesAuthentication() &&
                "127.0.0.1".equals(server.getLocalIp()) && player.getServer()==server &&
                DIMENSION_TESTER.equals(player.getUUID()) && "SoilTester".equals(player.getGameProfile().getName()) &&
                server.getPlayerList().getPlayers().size()==1 && server.getPlayerList().getPlayer(DIMENSION_TESTER)==player &&
                !server.getPlayerList().isOp(player.getGameProfile()) && player.connection!=null &&
                player.connection.player==player && player.connection.isAcceptingMessages() &&
                player.connection.getRemoteAddress() instanceof java.net.InetSocketAddress remote &&
                remote.getAddress()!=null && remote.getAddress().isLoopbackAddress() &&
                player.isAlive() && player.gameMode.getGameModeForPlayer()==mode &&
                !player.isPassenger() && !player.isVehicle() && !player.isSleeping() &&
                player.containerMenu==player.inventoryMenu && player.inventoryMenu.getCarried().isEmpty();
    }
    private boolean hopperFixture(ServerPlayer player) {
        return dimensionFixture(player) && player.serverLevel()==server.overworld() && player.getInventory().isEmpty() &&
                player.position().equals(new Vec3(8.5,70,10.5));
    }
    @SubscribeEvent(priority=net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public void staleChest(CommandEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks")) return;
        var parsed=event.getParseResults();
        var line=parsed.getReader().getString();
        boolean arm=line.equals("soilhello hoppermove pushdouble deny");
        boolean clear=line.equals("soilhello hoppermove abort") || line.equals("soilhello hoppermove cleanup");
        if (!arm && !clear && !line.matches("soilhello hoppermove stalepair soil_move_[0-9a-z]{8,12}")) return;
        var source=parsed.getContext().getSource();
        if (!(source.getEntity() instanceof ServerPlayer player) || source.source!=player) return;
        if (clear) {
            if (hopperArmed!=null && hopperArmed.connection()==player.connection) hopperArmed=null;
            return;
        }
        if (!hopperFixture(player) || source.getLevel()!=server.overworld()) return;
        if (arm) {
            if (hopperArmed!=null) throw new AssertionError("Duplicate hopper arm");
            hopperArmed=new HopperArm(player.connection,null);
            return; // The Bukkit listener must still arm its ordinary cancellation check.
        }
        if (hopperArmed==null || hopperArmed.connection()!=player.connection || hopperArmed.owner()!=null) return;
        hopperArmed=null;
        event.setCanceled(true);
        try {
            var owner=line.substring(line.lastIndexOf(' ')+1);
            HopperChestProbe.run(server.overworld(),owner);
            if (!HopperChestProbe.directPull(server.overworld(),owner,false)) throw new AssertionError("Control pull failed");
            LOG.info("SOIL_HOPPER_CONTROL_PULL_MOVED");
            hopperArmed=new HopperArm(player.connection,owner);
            LOG.info("SOIL_HOPPER_STALE_PAIR_OK");
        } catch (RuntimeException | AssertionError failure) {
            LOG.error("SOIL_HOPPER_STALE_PAIR_REJECTED",failure);
        }
    }
    private byte[] nestedHopper(String sender,byte[] data) {
        if (!server.isSameThread() || !sender.equals("plugin:soilwelcome") || hopperArmed==null || hopperArmed.owner()==null)
            throw new AssertionError("Unexpected nested hopper request");
        var player=Objects.requireNonNull(server.getPlayerList().getPlayer(UUID.fromString(text(data))));
        if (player.connection!=hopperArmed.connection() || !hopperFixture(player))
            throw new AssertionError("Stale nested hopper request");
        var owner=hopperArmed.owner();
        hopperArmed=null;
        boolean moved=HopperChestProbe.directPull(server.overworld(),owner,true);
        LOG.info("SOIL_HOPPER_NESTED_PULL_{}",moved ? "MOVED" : "BLOCKED");
        return bytes(moved ? "moved" : "blocked");
    }
    @SubscribeEvent public void hopperExit(net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && hopperArmed!=null && player.connection==hopperArmed.connection())
            hopperArmed=null;
    }
    // Only the connection that completed the first native return may use the second return.
    @SubscribeEvent public void dimensionArrival(net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || teleporterUsed || dimensionConnection!=null ||
                event.getFrom()!=Level.NETHER || event.getTo()!=Level.OVERWORLD ||
                !(event.getEntity() instanceof ServerPlayer player) || !dimensionFixture(player) ||
                player.serverLevel()!=server.overworld() || !DIMENSION_HOME.equals(player.position())) return;
        dimensionConnection=player.connection;
    }
    @SubscribeEvent(priority=net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public void dimensionReturn(CommandEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") ||
                !event.getParseResults().getReader().getString().equals("soilhello dimensionprobe forgehome")) return;
        var source=event.getParseResults().getContext().getSource();
        if (!(source.getEntity() instanceof ServerPlayer player) || source.source!=player ||
                !dimensionFixture(player) || source.getLevel()!=player.serverLevel() ||
                player.level().dimension()!=Level.NETHER || !player.position().equals(new Vec3(7.5,160,0.5))) return;
        event.setCanceled(true);
        var connection=player.connection;
        if (teleporterUsed || connection!=dimensionConnection || player.isChangingDimension()) {
            LOG.error("SOIL_DIMENSION_TELEPORTER_REJECTED unexpected transfer or connection");
            return;
        }
        teleporterUsed=true;
        dimensionConnection=null;
        var home=server.overworld();
        var feet=BlockPos.containing(DIMENSION_HOME);
        var chunk=home.getChunkSource().getChunkNow(feet.getX()>>4,feet.getZ()>>4);
        if (chunk==null || !chunk.getBlockState(feet).isAir() || !chunk.getBlockState(feet.above()).isAir()) {
            LOG.error("SOIL_DIMENSION_TELEPORTER_REJECTED destination unavailable");
            return;
        }
        // Forge has already removed the player from the source level when it asks for the
        // destination. Supply it directly, without looking for a portal or placing blocks.
        var destination=new PortalInfo(DIMENSION_HOME,Vec3.ZERO,player.getYRot(),player.getXRot());
        var teleporter=new ITeleporter() {
            int lookups,placements;
            @Override public PortalInfo getPortalInfo(Entity entity,ServerLevel to,Function<ServerLevel,PortalInfo> fallback) {
                lookups++;
                return destination;
            }
            @Override public Entity placeEntity(Entity entity,ServerLevel from,ServerLevel to,float yaw,
                                                Function<Boolean,Entity> reposition) {
                placements++;
                return reposition.apply(false);
            }
            @Override public boolean playTeleportSound(ServerPlayer entity,ServerLevel from,ServerLevel to) { return false; }
        };
        var result=player.changeDimension(home,teleporter);
        if (result!=player || teleporter.lookups!=1 || teleporter.placements!=1 ||
                player.connection!=connection || !dimensionFixture(player) || player.serverLevel()!=home ||
                home.getEntity(DIMENSION_TESTER)!=player || !DIMENSION_HOME.equals(player.position())) {
            LOG.error("SOIL_DIMENSION_TELEPORTER_REJECTED incomplete native transfer");
            return;
        }
        LOG.info("SOIL_DIMENSION_TELEPORTER_OK");
    }
    // PlayerList has discarded the old entity but can still publish it in
    // the UUID map until restoreFrom returns. Neither side may act as a live
    // command sender during this interval. Probe requirements without executing.
    @SubscribeEvent public void cloneCommands(net.minecraftforge.event.entity.player.PlayerEvent.Clone event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !event.isWasDeath() ||
                !(event.getOriginal() instanceof ServerPlayer prior) ||
                !(event.getEntity() instanceof ServerPlayer next) ||
                !prior.getGameProfile().getName().equals("SoilAudience")) return;
        if (server==null || !server.isSameThread() || prior==next || !prior.getUUID().equals(next.getUUID()))
            throw new AssertionError("Unexpected audience clone");
        var dispatcher=server.getCommands().getDispatcher();
        var root=Objects.requireNonNull(dispatcher.getRoot().getChild("soilhello"));
        var old=prior.createCommandSourceStack().withSuppressedOutput();
        var parsed=dispatcher.parse(AUDIENCE_LINE,old);
        var command=new CommandEvent(parsed);
        boolean cancelled=MinecraftForge.EVENT_BUS.post(command);
        if (command.getParseResults()!=parsed || !AUDIENCE_LINE.equals(parsed.getReader().getString()))
            throw new AssertionError("Discarded clone command reached the plugin rewriter");
        // The client must receive only the replacement's tree, even with a
        // mod requesting an immediate refresh on the original connection.
        server.getCommands().sendCommands(prior);
        LOG.info("SOIL_CLONE_COMMAND removed={} old={} replacement={} cancelled={}",prior.isRemoved(),
                root.canUse(old),root.canUse(next.createCommandSourceStack()),cancelled);
    }
    // Capture after the respawn fixture, while this exact connection can still parse /soilhello.
    @SubscribeEvent(priority=net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public void captureAudienceCommand(CommandEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || firstAudienceExit || audienceCommand!=null || server==null) return;
        var parsed=event.getParseResults();
        if (!parsed.getReader().getString().equals("soilinterop sessionexit") ||
                !(parsed.getContext().getSource().getEntity() instanceof ServerPlayer caller) ||
                !caller.getGameProfile().getName().equals("SoilTester")) return;
        if (!server.isSameThread() || server.getPlayerList().getPlayer(caller.getUUID())!=caller)
            throw new AssertionError("Unexpected session exit caller");
        var player=Objects.requireNonNull(server.getPlayerList().getPlayerByName("SoilAudience"));
        var source=player.createCommandSourceStack().withSuppressedOutput();
        var dispatcher=server.getCommands().getDispatcher();
        var root=dispatcher.getRoot().getChild("soilhello");
        var saved=dispatcher.parse(AUDIENCE_LINE,source);
        if (root==null || !root.canUse(source) || saved.getReader().canRead() ||
                saved.getContext().getCommand()==null || saved.getContext().getSource()!=source)
            throw new AssertionError("Expected a usable original audience command");
        audienceCommand=saved;
        LOG.info("SOIL_COMMAND_SOURCE_CAPTURED");
    }
    // Forge posts logout before removing the native player from its UUID map.
    // Soil's normal-priority listener must already have retired the Bukkit session.
    @SubscribeEvent(priority=net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public void audienceExit(net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || firstAudienceExit ||
                !(event.getEntity() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilAudience")) return;
        firstAudienceExit=true;
        if (!server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID())!=player)
            throw new AssertionError("Missing native player during late logout");
        if (audienceCommand!=null && audienceCommand.getContext().getSource().getEntity()!=player)
            throw new AssertionError("Audience command belonged to another connection");
        try {
            var answer=text(endpoint.call("plugin:soilinterop/sessionexit",bytes(player.getUUID().toString())));
            if (answer.equals("hidden")) LOG.info("SOIL_SESSION_EXIT_HIDDEN");
            else LOG.error("SOIL_SESSION_EXIT_VISIBLE {}",answer);
        } catch (Exception error) { throw new IllegalStateException("Late logout probe failed",error); }
    }
    @SubscribeEvent(priority=net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public void audienceCommandRejoin(net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent event) {
        var saved=audienceCommand;
        if (saved==null || !firstAudienceExit || !Boolean.getBoolean("soilcheck.clicks") ||
                !(event.getEntity() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilAudience")) return;
        audienceCommand=null;
        var old=saved.getContext().getSource();
        if (!server.isSameThread() || !(old.getEntity() instanceof ServerPlayer previous) ||
                previous==player || previous.connection==player.connection || !previous.getUUID().equals(player.getUUID()) ||
                old.getServer()!=server || server.getPlayerList().getPlayer(player.getUUID())!=player ||
                player.connection.player!=player || !player.connection.isAcceptingMessages())
            throw new AssertionError("Expected a new audience connection for the original UUID");
        var fresh=player.createCommandSourceStack().withSuppressedOutput();
        var dispatcher=server.getCommands().getDispatcher();
        var root=dispatcher.getRoot().getChild("soilhello");
        if (root==null || root.canUse(old) || !root.canUse(fresh))
            throw new AssertionError("Command root did not distinguish the two audience connections");
        // Replay the already accepted parse without asking Brigadier to check the root again.
        try {
            if (dispatcher.execute(saved)!=0) throw new AssertionError("Retired command executed on the next login");
        } catch (CommandSyntaxException failure) {
            throw new AssertionError("Captured audience command was not executable",failure);
        }
        // Interaction.intercept rewrites this input. Post only the preprocess events, without
        // executing the fresh player's command or relying on Forge's return code for cancellation.
        var retired=new CommandEvent(saved);
        var current=new CommandEvent(dispatcher.parse(AUDIENCE_LINE,fresh));
        if (!MinecraftForge.EVENT_BUS.post(retired) || retired.getParseResults()!=saved ||
                !AUDIENCE_LINE.equals(retired.getParseResults().getReader().getString()) ||
                MinecraftForge.EVENT_BUS.post(current) ||
                !current.getParseResults().getReader().getString().equals("soilhello rewritten") ||
                current.getParseResults().getContext().getSource()!=fresh)
            throw new AssertionError("Command preprocess did not isolate the retired audience connection");
        LOG.info("SOIL_COMMAND_SOURCE_VERIFIED old=false fresh=true result=0 cancelled=true rewritten=true");
    }
    // A real bed normally changes the player's respawn point. Cancel just
    // that side effect for the disposable test bed, leaving sleep untouched.
    @SubscribeEvent public void sleepSpawn(net.minecraftforge.event.entity.player.PlayerSetSpawnEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !(event.getEntity() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilAudience") ||
                !new BlockPos(25,64,8).equals(event.getNewSpawn()) ||
                event.getSpawnLevel()!=net.minecraft.world.level.Level.OVERWORLD) return;
        if (!server.isSameThread() || event.isForced() || player.getRespawnPosition()!=null ||
                player.level().dimension()!=event.getSpawnLevel() ||
                !player.level().getBlockState(event.getNewSpawn()).is(Blocks.RED_BED))
            throw new AssertionError("Unexpected sleep probe spawn change");
        event.setCanceled(true);
        LOG.info("SOIL_SLEEP_SPAWN_PRESERVED");
    }
    private static void addProbe(AttachCapabilitiesEvent<ItemStack> event) {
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
    private static PermissionNode<?> exportedNode(String name) {
        return PermissionAPI.getRegisteredNodes().stream()
                .filter(n->n.getNodeName().equals("soilplugins.bukkit."+name)).findFirst().orElseThrow();
    }
    private static boolean exported(ServerPlayer player,String name) {
        return Boolean.TRUE.equals(PermissionAPI.getPermission(player,exportedNode(name)));
    }
    @SubscribeEvent(priority=net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public void earlyPermission(net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !(event.getEntity() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilAudience")) return;
        LOG.info("SOIL_PERMISSION_EARLY owner={} listed={} grant={} build={}",server.isSameThread(),
                server.getPlayerList().getPlayer(player.getUUID())==player,
                PermissionAPI.getPermission(player,GRANTED),PermissionAPI.getPermission(player,BUILD));
    }
    @SubscribeEvent public void respawnPermission(net.minecraftforge.event.entity.player.PlayerEvent.PlayerRespawnEvent event) {
        var old=permissionPlayer;
        if (old==null || !(event.getEntity() instanceof ServerPlayer player) || !old.getUUID().equals(player.getUUID())) return;
        LOG.info("SOIL_PERMISSION_HANDOFF owner={} listenerOld={} oldExported={} oldBuild={} freshExported={} freshBuild={}",
                server.isSameThread(),player.connection.player==old,
                exported(old,"soilcheck.exported"),PermissionAPI.getPermission(old,BUILD),
                exported(player,"soilcheck.exported"),PermissionAPI.getPermission(player,BUILD));
    }
    @SubscribeEvent public void permissionCommands(RegisterCommandsEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") ||
                !Files.isRegularFile(Path.of(".regionforge-test-only"),LinkOption.NOFOLLOW_LINKS)) return;
        var root=Commands.literal("soilpermprobe")
                .requires(s->s.source==s.getServer() && s.getEntity()==null && s.hasPermission(4));
        for (String stage:List.of("keep","left","check"))
            root.then(Commands.literal(stage).executes(c->permissionProbe(c.getSource().getServer(),stage)));
        event.getDispatcher().register(root);
    }
    private int permissionProbe(MinecraftServer owner,String stage) {
        if (owner!=server || !owner.isSameThread() || !owner.isDedicatedServer() || owner.usesAuthentication() ||
                !"127.0.0.1".equals(owner.getLocalIp()) ||
                !"soilplugins:bridge".equals(PermissionAPI.getActivePermissionHandler().toString())) return 0;
        var list=owner.getPlayerList();
        if (list.getPlayer(DIMENSION_TESTER)==null) return 0;
        var player=list.getPlayerByName("SoilAudience");
        var old=permissionPlayer;
        if (stage.equals("left")) {
            if (old==null || permissionLeft || !firstAudienceExit || player!=null ||
                    list.getPlayer(old.getUUID())!=null || list.getPlayers().size()!=1 ||
                    !old.isRemoved() || old.connection.isAcceptingMessages()) return 0;
            permissionLeft=true;
            LOG.info("SOIL_PERMISSION_LEFT owner=true exported={} build={} offlineBuild={} offlineExported={} limit={} allowed={} blocked={}",
                    exported(old,"soilcheck.exported"),PermissionAPI.getPermission(old,BUILD),
                    PermissionAPI.getOfflinePermission(old.getUUID(),BUILD),
                    PermissionAPI.getOfflinePermission(old.getUUID(),exportedNode("soilcheck.exported")),
                    PermissionAPI.getPermission(old,LIMIT),PermissionAPI.getPermission(old,DYNAMIC,WORLD.createContext("allowed")),
                    PermissionAPI.getPermission(old,DYNAMIC,WORLD.createContext("blocked")));
            return 1;
        }
        if (player==null || list.getPlayers().size()!=2 || list.getPlayer(player.getUUID())!=player ||
                list.isOp(player.getGameProfile()) || !player.isAlive() || player.connection.player!=player ||
                !player.connection.isAcceptingMessages() ||
                !(player.connection.getRemoteAddress() instanceof java.net.InetSocketAddress remote) ||
                remote.getAddress()==null || !remote.getAddress().isLoopbackAddress()) return 0;
        if (stage.equals("keep") && old==null && !firstAudienceExit) {
            permissionPlayer=player;
            LOG.info("SOIL_PERMISSION_KEEP owner=true exported={} build={}",
                    exported(player,"soilcheck.exported"),PermissionAPI.getPermission(player,BUILD));
            return 1;
        }
        if (old==null || old==player || !old.getUUID().equals(player.getUUID()) || !old.isRemoved()) return 0;
        if (stage.equals("keep")) {
            if (firstAudienceExit || old.connection!=player.connection) return 0;
            permissionPlayer=player;
            LOG.info("SOIL_PERMISSION_RESPAWN owner=true replaced=true shared=true oldExported={} oldBuild={} freshExported={} freshBuild={}",
                    exported(old,"soilcheck.exported"),PermissionAPI.getPermission(old,BUILD),
                    exported(player,"soilcheck.exported"),PermissionAPI.getPermission(player,BUILD));
            return 1;
        }
        if (!permissionLeft || old.connection==player.connection || old.connection.isAcceptingMessages()) return 0;
        permissionPlayer=null;
        permissionLeft=false;
        var fake=net.minecraftforge.common.util.FakePlayerFactory.get(player.serverLevel(),
                new com.mojang.authlib.GameProfile(UUID.randomUUID(),"[TestMachine]"));
        var alias=net.minecraftforge.common.util.FakePlayerFactory.get(player.serverLevel(),player.getGameProfile());
        if (list.getPlayer(fake.getUUID())!=null || list.getPlayer(alias.getUUID())!=player ||
                fake.isAddedToWorld() || alias.isAddedToWorld()) return 0;
        LOG.info("SOIL_PERMISSION_ACTORS owner=true defaultGrant={} defaultDeny={} aliasExported={} aliasBuild={} aliasGrant={}",
                PermissionAPI.getPermission(fake,GRANTED),PermissionAPI.getPermission(fake,BUILD),
                exported(alias,"soilcheck.exported"),PermissionAPI.getPermission(alias,BUILD),PermissionAPI.getPermission(alias,GRANTED));
        int[] calls={0};
        boolean allowed;
        try (var deny=endpoint.permissions((id,key)->{
            if (!fake.getUUID().equals(id) || !key.equals("soil.mapped")) return Soil.Decision.UNSET;
            calls[0]++;
            return Soil.Decision.DENY;
        })) {
            allowed=PermissionAPI.getPermission(fake,GRANTED);
        }
        LOG.info("SOIL_PERMISSION_PROVIDER owner=true calls={} allowed={} restored={}",
                calls[0],allowed,PermissionAPI.getPermission(fake,GRANTED));
        // Only this unlisted probe changes identity, synchronously and outside the world index.
        UUID original=fake.getUUID(), changed=UUID.randomUUID();
        if (list.getPlayer(changed)!=null || player.serverLevel().getEntity(original)!=null ||
                player.serverLevel().getEntity(changed)!=null || original.equals(changed)) return 0;
        try (var grant=endpoint.permissions((id,key)->{
            if (!original.equals(id) || !key.equals("soilcheck.build")) return Soil.Decision.UNSET;
            fake.setUUID(changed);
            return Soil.Decision.ALLOW;
        })) {
            allowed=PermissionAPI.getPermission(fake,BUILD);
            if (!fake.getUUID().equals(changed)) return 0;
        } finally { fake.setUUID(original); }
        LOG.info("SOIL_PERMISSION_DRIFT owner=true granted={} restored={} defaultBuild={}",
                allowed,fake.getUUID().equals(original),PermissionAPI.getPermission(fake,BUILD));
        // Let the driver assert every observation after a clean shutdown, including a failing control.
        LOG.info("SOIL_PERMISSION_CHECK owner=true replaced=true oldExported={} oldBuild={} freshExported={} freshBuild={} offlineBuild={} offlineExported={} offlineLimit={}",
                exported(old,"soilcheck.exported"),PermissionAPI.getPermission(old,BUILD),
                exported(player,"soilcheck.exported"),PermissionAPI.getPermission(player,BUILD),
                PermissionAPI.getOfflinePermission(player.getUUID(),BUILD),
                PermissionAPI.getOfflinePermission(player.getUUID(),exportedNode("soilcheck.exported")),
                PermissionAPI.getOfflinePermission(player.getUUID(),LIMIT));
        return 1;
    }
    @SubscribeEvent public void earlier(net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickBlock e) {
        if (!Boolean.getBoolean("soilcheck.clicks") || e.getItemStack().getItem()!=Items.GLASS) return;
        var pos=e.getPos();
        if (pos.getX()!=10 || pos.getY()!=63 || pos.getZ()!=-1) return;
        e.setUseItem(net.minecraftforge.eventbus.api.Event.Result.DENY);
        LOG.info("SOIL_CLICK_FORGE_DENY");
    }
    // One synchronous trace spans the Forge callbacks and Bukkit MONITOR.
    // stdout and stderr can be drained in either order by the server driver.
    private String handPhase;
    private ItemStack handPearls;
    private Runnable pendingHandCheck;
    private int handTick;
    private void nextHandTick(Runnable check) {
        if (pendingHandCheck!=null) throw new AssertionError("Forge hand overlapping actions");
        handTick=server.getTickCount();
        pendingHandCheck=check;
    }
    // Only the marked gear acts as a sustained-use item. The packet handler
    // calls onStopUsing synchronously between the Bukkit decision and its write.
    private final class HeldGear extends Item {
        private int uses;
        private HeldGear() { super(new Item.Properties()); }
        private boolean marked(ItemStack stack) {
            return stack.hasTag() && stack.getTag().getShort("soil_held_forge")==113;
        }
        @Override public int getUseDuration(ItemStack stack) {
            return marked(stack) ? 72000 : super.getUseDuration(stack);
        }
        private void check(ServerPlayer player,ItemStack stack) {
            if (!server.isSameThread() || !player.getGameProfile().getName().equals("SoilTester") ||
                    server.getPlayerList().getPlayer(player.getUUID())!=player || !player.isCreative() ||
                    player.containerMenu!=player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty() ||
                    player.getInventory().getItem(0)!=stack || stack.getCount()!=1 || !marked(stack))
                throw new AssertionError("Forge held item session");
        }
        @Override public InteractionResultHolder<ItemStack> use(Level level,Player actor,InteractionHand hand) {
            var stack=actor.getItemInHand(hand);
            if (!(actor instanceof ServerPlayer player) || hand!=InteractionHand.MAIN_HAND || !marked(stack))
                return super.use(level,actor,hand);
            check(player,stack);
            int step=++uses;
            player.startUsingItem(hand);
            nextHandTick(()->{
                check(player,stack);
                if (player.getInventory().selected!=0 || !player.isUsingItem() || player.getUseItem()!=stack ||
                        player.getUsedItemHand()!=hand || player.getTicksUsingItem()<=0)
                    throw new AssertionError("Forge held item did not stay in use");
                LOG.info("SOIL_HELD_FORGE_USING_{}",step);
            });
            return InteractionResultHolder.consume(stack);
        }
        @Override public void onStopUsing(ItemStack stack,LivingEntity actor,int remaining) {
            if (!(actor instanceof ServerPlayer player) || !marked(stack)) return;
            check(player,stack);
            if (!player.isUsingItem() || player.getUseItem()!=stack || player.getUsedItemHand()!=InteractionHand.MAIN_HAND ||
                    player.getInventory().selected!=0 || remaining<=0 || remaining>=getUseDuration(stack))
                throw new AssertionError("Forge held item stopped outside the original use");
            if (uses==1) {
                player.getInventory().selected=8;
                player.connection.send(new ClientboundSetCarriedItemPacket(8));
            } else if (uses==2) {
                // The bridge must repair a silent edit, but not repeat the
                // explicit notification already sent by the first callback.
                player.getInventory().selected=7;
            }
            LOG.info("SOIL_HELD_FORGE_STOP_{}",player.getInventory().selected);
            nextHandTick(()->{
                check(player,stack);
                if (player.isUsingItem() || !player.getUseItem().isEmpty())
                    throw new AssertionError("Forge held item still in use");
                LOG.info("SOIL_HELD_FORGE_AFTER_{}",player.getInventory().selected);
            });
        }
    }
    @SubscribeEvent public void handTickEnd(net.minecraftforge.event.TickEvent.ServerTickEvent event) {
        if (pendingHandCheck==null || event.phase!=net.minecraftforge.event.TickEvent.Phase.END ||
                event.getServer()!=server || server.getTickCount()==handTick) return;
        var check=pendingHandCheck;
        pendingHandCheck=null;
        // Keep the server available for the driver's cleanup on a failed check.
        try { check.run(); }
        catch (AssertionError failure) { LOG.error("Forge hand check failed at "+handPhase,failure); }
    }
    private static boolean handSite(ServerPlayer player) {
        return Boolean.getBoolean("soilcheck.clicks") && player.getGameProfile().getName().equals("SoilTester") &&
                player.blockPosition().equals(new BlockPos(22,64,30));
    }
    private void handStep(String expected,String next) {
        if (!expected.equals(handPhase)) throw new AssertionError("Forge hand order "+handPhase+" -> "+next);
        handPhase=next;
        LOG.info("SOIL_FORGE_HANDS_{}",next);
    }
    private static void handStack(ItemStack stack,Item type,int count,int marker,int model) {
        var tag=new CompoundTag();
        tag.putShort("soil_forge_hands",(short)marker);
        tag.putInt("CustomModelData",model);
        if (!stack.is(type) || stack.getCount()!=count || !tag.equals(stack.getTag()))
            throw new AssertionError("Forge hand stack "+stack.save(new CompoundTag()));
    }
    private void checkHandSession(ServerPlayer player) {
        var inv=player.getInventory();
        if (!server.isSameThread() || !handSite(player) || player.serverLevel()!=server.overworld() ||
                server.getPlayerList().getPlayer(player.getUUID())!=player || inv.selected!=0 ||
                player.gameMode.getGameModeForPlayer()!=GameType.SURVIVAL || player.containerMenu!=player.inventoryMenu ||
                !player.inventoryMenu.getCarried().isEmpty()) throw new AssertionError("Forge hand session");
        for (int i=0;i<inv.getContainerSize();i++) if (i!=0 && i!=40 && !inv.getItem(i).isEmpty())
            throw new AssertionError("Forge hand extra slot "+i);
    }
    private void checkHands(ServerPlayer player,boolean swapped,int count) {
        checkHandSession(player);
        if (swapped) {
            handStack(player.getMainHandItem(),Items.COPPER_INGOT,count,102,813);
            handStack(player.getOffhandItem(),Items.GOLD_NUGGET,4,101,814);
        } else {
            handStack(player.getMainHandItem(),Items.GOLD_NUGGET,5,101,811);
            handStack(player.getOffhandItem(),Items.COPPER_INGOT,3,102,812);
        }
    }
    private void checkPearls(ServerPlayer player,boolean swapped) {
        checkHandSession(player);
        if ((swapped ? player.getOffhandItem() : player.getMainHandItem())!=handPearls ||
                !(swapped ? player.getMainHandItem() : player.getOffhandItem()).isEmpty() ||
                handPearls.getMaxStackSize()!=16) throw new AssertionError("Forge hand pearl identity or limit");
        handStack(handPearls,Items.ENDER_PEARL,17,103,815);
    }
    private byte[] handMonitor(String sender,byte[] data) {
        if (!server.isSameThread() || !sender.equals("plugin:soilwelcome"))
            throw new AssertionError("Forge hand monitor caller");
        var args=text(data).split(" ");
        var player=Objects.requireNonNull(server.getPlayerList().getPlayer(UUID.fromString(args[1])));
        switch (args[0]) {
            case "swap" -> { checkHands(player,false,5);handStep("EDIT","BUKKIT_SWAP"); }
            case "drop1" -> { checkHands(player,true,2);handStep("SWAPPED","BUKKIT_DROP1"); }
            case "drop2" -> { checkHands(player,true,2);handStep("REFUNDED","BUKKIT_DROP2"); }
            case "pearls" -> {
                checkHandSession(player);
                if (!"DROPPED".equals(handPhase) || !player.getInventory().isEmpty())
                    throw new AssertionError("Forge hand pearl setup");
                handPearls=new ItemStack(Items.ENDER_PEARL,17);
                handPearls.getOrCreateTag().putShort("soil_forge_hands",(short)103);
                handPearls.getOrCreateTag().putInt("CustomModelData",815);
                player.getInventory().setItem(0,handPearls);
                checkPearls(player,false);
                handStep("DROPPED","PEARLS_READY");
            }
            default -> throw new AssertionError("Forge hand monitor action");
        }
        return data;
    }
    @SubscribeEvent public void swapHands(net.minecraftforge.event.entity.living.LivingSwapItemsEvent.Hands event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !handSite(player)) return;
        if (event.isCanceled() || event.getItemSwappedToMainHand()!=player.getOffhandItem() ||
                event.getItemSwappedToOffHand()!=player.getMainHandItem()) throw new AssertionError("Forge hand proposal");
        if (handPearls!=null) {
            checkPearls(player,false);
            handStep("PEARLS_READY","PEARLS_SWAP");
            nextHandTick(()->{
                checkPearls(player,true);
                handPearls=null;
                handStep("PEARLS_SWAP","PEARLS_KEPT");
            });
            return;
        }
        checkHands(player,false,5);
        boolean cancel="READY".equals(handPhase);
        if (cancel) {
            event.setCanceled(true);
            handStep("READY","CANCEL");
        } else {
            var target=event.getItemSwappedToMainHand().copy();
            target.setCount(2);
            target.getOrCreateTag().putInt("CustomModelData",813);
            event.setItemSwappedToMainHand(target);
            handStep("KEPT","EDIT");
        }
        nextHandTick(()->{
            checkHands(player,!cancel,cancel ? 5 : 2);
            handStep(cancel ? "CANCEL" : "BUKKIT_SWAP",cancel ? "KEPT" : "SWAPPED");
        });
    }
    @SubscribeEvent public void handToss(net.minecraftforge.event.entity.item.ItemTossEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player) || !handSite(player)) return;
        checkHands(player,true,1);
        var entity=event.getEntity();
        handStack(entity.getItem(),Items.COPPER_INGOT,1,102,813);
        if (event.isCanceled() || player.serverLevel().getEntity(entity.getUUID())!=null)
            throw new AssertionError("Forge hand toss already resolved");
        entity.addTag("soil_forge_hands");
        entity.setNeverPickUp();
        entity.setNoGravity(true);
        entity.setDeltaMovement(0,0,0);
        boolean refund="BUKKIT_DROP1".equals(handPhase);
        if (refund) {
            // Forge cancellation suppresses spawning. The mod must itself return
            // the already-debited unit, and the bridge must not return it again.
            var unit=entity.getItem().copy();
            if (!player.getInventory().add(0,unit) || !unit.isEmpty()) throw new AssertionError("Forge hand refund");
            event.setCanceled(true);
            checkHands(player,true,2);
            handStep("BUKKIT_DROP1","CANCEL_TOSS");
        } else handStep("BUKKIT_DROP2","ALLOW_TOSS");
        nextHandTick(()->{
            checkHands(player,true,refund ? 2 : 1);
            if (player.serverLevel().getEntity(entity.getUUID())!=(refund ? null : entity))
                throw new AssertionError("Forge hand dropped entity mismatch");
            handStep(refund ? "CANCEL_TOSS" : "ALLOW_TOSS",refund ? "REFUNDED" : "DROPPED");
        });
    }
    private boolean cancelledPickup;
    @SubscribeEvent public void beforePickup(net.minecraftforge.event.entity.player.EntityItemPickupEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks")) return;
        var entity=event.getItem();
        var uuid=entity.getUUID();
        long id=uuid.getLeastSignificantBits();
        if (uuid.getMostSignificantBits()!=0x534f494c00000000L || id<81 || id>84 ||
                !entity.getTags().contains("soil_forge_pickup")) return;
        var stack=entity.getItem();
        boolean replaced=id==82 && stack.is(Items.IRON_INGOT);
        if (!server.isSameThread() || !(event.getEntity() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilTester") || player.isCreative() || player.isSpectator() ||
                !player.getInventory().isEmpty() || player.getInventory().selected!=0 || event.isCanceled() ||
                entity.getX()!=18.5 || entity.getY()!=64.25 || entity.getZ()!=27.5 || entity.hasPickUpDelay() ||
                !(replaced ? stack.getCount()==5 : stack.is(Items.PAPER) && stack.getCount()==2) ||
                stack.getTag()==null || stack.getTag().getShort("soil_forge_pickup")!=id)
            throw new AssertionError("Unexpected Forge pickup fixture "+id);
        if (id==81) {
            entity.setPos(26.5,64.25,27.5);
            LOG.info("SOIL_PICKUP_FORGE_MOVED");
        } else if (id==82 && !replaced) {
            var replacement=new ItemStack(Items.IRON_INGOT,5);
            replacement.setTag(stack.getTag().copy());
            entity.setItem(replacement);
            LOG.info("SOIL_PICKUP_FORGE_REPLACED");
        } else if (id==83 && !cancelledPickup) {
            event.setCanceled(true);
            cancelledPickup=true;
            LOG.info("SOIL_PICKUP_FORGE_CANCELLED");
        } else if (id==84) {
            // No cancellation, motion, delay or stack change. The game mode
            // alone must invalidate the collision already in progress.
            var origin=player.position();
            var inventory=player.getInventory();
            if (player.gameMode.getGameModeForPlayer()!=GameType.SURVIVAL ||
                    player.containerMenu!=player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty())
                throw new AssertionError("Unexpected pre-pickup mode or cursor");
            player.setGameMode(GameType.SPECTATOR);
            if (!player.isSpectator() || !origin.equals(player.position()) || event.isCanceled() ||
                    player.getInventory()!=inventory || !inventory.isEmpty() || inventory.selected!=0 ||
                    !player.inventoryMenu.getCarried().isEmpty() || entity.getItem()!=stack || entity.hasPickUpDelay())
                throw new AssertionError("Forge spectator switch changed the pickup context");
            LOG.info("SOIL_PICKUP_FORGE_SPECTATOR");
        } else {
            // Freeze only on the next touch. An earlier delay would mask a
            // stale original stack or an ignored cancellation on the first one.
            entity.setNeverPickUp();
            LOG.info("SOIL_PICKUP_FORGE_HELD_{}",id);
        }
    }
    private record TossClose(ServerPlayer player,net.minecraft.world.inventory.ChestMenu menu,String phase) {}
    private TossClose closingToss;

    // Close from inside the native toss hook, before the item is added to the world.
    @SubscribeEvent public void toss(net.minecraftforge.event.entity.item.ItemTossEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !(event.getPlayer() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilTester") ||
                !(player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu menu) ||
                menu.getRowCount()!=1) return;
        var stack=event.getEntity().getItem();
        boolean slot=stack.is(Items.EMERALD) && stack.getCount()==1;
        if (!slot && !(stack.is(Items.AMETHYST_SHARD) && stack.getCount()==2)) return;
        if (!server.isSameThread() || !menu.getCarried().isEmpty() ||
                !menu.getSlot(slot ? 0 : 1).getItem().isEmpty()) throw new AssertionError("Toss not debited");
        event.getEntity().setNeverPickUp();
        event.getEntity().addTag("soil_toss");
        if (closingToss!=null) throw new AssertionError("Nested toss fixture");
        closingToss=new TossClose(player,menu,slot ? "slot" : "cursor");
        try {
            player.closeContainer();
            if (closingToss!=null) throw new AssertionError("Missing Forge toss close event");
        } finally { closingToss=null; }
        if (player.containerMenu!=player.inventoryMenu || stack.getCount()!=(slot ? 1 : 2))
            throw new AssertionError("Toss changed during close");
        LOG.info("SOIL_TOSS_CLOSED {}",slot ? "slot" : "cursor");
    }
    @SubscribeEvent(priority=net.minecraftforge.eventbus.api.EventPriority.HIGH)
    public void reclose(net.minecraftforge.event.entity.player.PlayerContainerEvent.Close event) {
        var pending=closingToss;
        if (pending==null || event.getEntity()!=pending.player() || event.getContainer()!=pending.menu()) return;
        var player=pending.player();
        if (!server.isSameThread() || player.containerMenu!=event.getContainer() ||
                event.getContainer()==player.inventoryMenu) throw new AssertionError("Wrong closing toss menu");
        // Disarm before entering the plugin. A recursive native event must never
        // recurse into this channel, even if the bridge's close guard regresses.
        closingToss=null;
        var request=bytes(player.getUUID()+" "+pending.phase());
        try {
            if (!Arrays.equals(request,endpoint.call("plugin:soilwelcome/reclose",request)))
                throw new AssertionError("Wrong toss close reply");
        } catch (Exception error) { throw new IllegalStateException("Toss reclose channel failed",error); }
        LOG.info("SOIL_RECLOSE_RETURNED {}",pending.phase());
    }
    private net.minecraft.world.inventory.ChestMenu hotMenu;
    private int hotCloses;
    private static void checkHotDebit(ServerPlayer player,net.minecraft.world.inventory.ChestMenu menu) {
        if (!player.getInventory().isEmpty() || !menu.getCarried().isEmpty() || !player.inventoryMenu.getCarried().isEmpty())
            throw new AssertionError("Unexpected hot close player items");
        var top=menu.getContainer();
        for (int i=0;i<top.getContainerSize();i++) {
            var stack=top.getItem(i);
            if (i==1 ? !stack.is(Items.RABBIT_HIDE) || stack.getCount()!=3 : !stack.isEmpty())
                throw new AssertionError("Unexpected hot close slot "+i+": "+stack);
        }
    }
    @SubscribeEvent public void hotDrop(net.minecraftforge.event.entity.item.ItemTossEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !(event.getPlayer() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilTester") ||
                !(player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu menu) ||
                menu.getRowCount()!=1 || !event.getEntity().getItem().is(Items.NAUTILUS_SHELL) ||
                !endpoint.channels().contains(new Soil.Channel("plugin:soilwelcome/hotclose",false))) return;
        var entity=event.getEntity();
        if (!server.isSameThread() || event.isCanceled() || entity.getItem().getCount()!=1 ||
                player.isCreative() || player.isSpectator() || hotMenu!=null)
            throw new AssertionError("Unexpected hot close drop");
        checkHotDebit(player,menu);
        entity.setNeverPickUp();
        entity.addTag("soil_hotclose");
        hotMenu=menu;
        try {
            player.closeContainer();
            if (hotCloses!=1 || player.containerMenu!=player.inventoryMenu ||
                    !entity.getItem().is(Items.NAUTILUS_SHELL) || entity.getItem().getCount()!=1)
                throw new AssertionError("Incorrect hot close return");
            checkHotDebit(player,menu);
            LOG.info("SOIL_HOTCLOSE_CLOSED");
        } finally { hotMenu=null; }
    }
    @SubscribeEvent(priority=net.minecraftforge.eventbus.api.EventPriority.HIGH)
    public void hotClose(net.minecraftforge.event.entity.player.PlayerContainerEvent.Close event) {
        if (hotMenu==null || event.getContainer()!=hotMenu) return;
        if (++hotCloses!=1 || !server.isSameThread() || !(event.getEntity() instanceof ServerPlayer player) ||
                player.containerMenu!=hotMenu) throw new AssertionError("Wrong or recursive hot close");
        checkHotDebit(player,hotMenu);
        LOG.info("SOIL_HOTCLOSE_DEBITED");
        var request=bytes(player.getUUID().toString());
        try {
            if (!Arrays.equals(request,endpoint.call("plugin:soilwelcome/hotclose",request)))
                throw new AssertionError("Wrong hot close reply");
        } catch (Exception error) { throw new IllegalStateException("Hot close channel failed",error); }
        checkHotDebit(player,hotMenu);
        LOG.info("SOIL_HOTCLOSE_RETURNED");
    }
    @SubscribeEvent public void openingSword(net.minecraftforge.event.entity.player.PlayerContainerEvent.Open event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !(event.getEntity() instanceof ServerPlayer player) ||
                !(event.getContainer() instanceof net.minecraft.world.inventory.ChestMenu menu) || menu.getRowCount()!=1 ||
                !menu.getContainer().getItem(8).is(Items.DIAMOND_SWORD) || endpoint==null ||
                !endpoint.channels().contains(new Soil.Channel("plugin:soilinterop/openingclear",false))) return;
        if (!server.isSameThread() || server.usesAuthentication() || !"127.0.0.1".equals(server.getLocalIp()) ||
                !DIMENSION_TESTER.equals(player.getUUID()) || player.containerMenu!=menu ||
                menu.getContainer().getItem(8).getTag()==null || !menu.getContainer().getItem(8).getTag().contains("Damage"))
            throw new AssertionError("Missing native sword defaults during open");
        var request=bytes(player.getUUID().toString());
        try {
            if (!Arrays.equals(request,endpoint.call("plugin:soilinterop/openingclear",request)) ||
                    !menu.getContainer().getItem(8).isEmpty())
                throw new AssertionError("Sword not cleared during Forge Open");
        } catch (Exception error) { throw new IllegalStateException("Forge opening clear failed",error); }
        LOG.info("SOIL_MENU_OPEN_CLEAR");
    }
    @SubscribeEvent public void refill(net.minecraftforge.event.entity.item.ItemTossEvent event) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !(event.getPlayer() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilTester") ||
                !(player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu menu) ||
                menu.getRowCount()!=1 || !event.getEntity().getItem().is(Items.PRISMARINE_CRYSTALS) ||
                !endpoint.channels().contains(new Soil.Channel("plugin:soilwelcome/refill",false))) return;
        var entity=event.getEntity();
        var top=menu.getContainer();
        if (!server.isSameThread() || player.isCreative() || player.isSpectator() || event.isCanceled() ||
                entity.getItem().getCount()!=1 || !top.isEmpty() || !menu.getCarried().isEmpty() ||
                !player.getInventory().isEmpty()) throw new AssertionError("Refill callback before debit");
        entity.setNeverPickUp();
        entity.addTag("soil_refill");
        LOG.info("SOIL_REFILL_DEBITED {}",top.getItem(0).getCount());
        // The plugin must observe the debit and publish its addItem write back
        // into this native container before the synchronous call returns.
        byte[] reply;
        try { reply=endpoint.call("plugin:soilwelcome/refill",bytes(player.getUUID().toString())); }
        catch (Exception error) { throw new IllegalStateException("Refill channel failed",error); }
        var item=top.getItem(0);
        if (!Arrays.equals(reply,new byte[]{1}) || player.containerMenu!=menu || !menu.getCarried().isEmpty() ||
                !player.getInventory().isEmpty() || !item.is(Items.PRISMARINE_CRYSTALS) || item.getCount()!=1 ||
                !entity.getItem().is(Items.PRISMARINE_CRYSTALS) || entity.getItem().getCount()!=1 ||
                entity.getItem()==item) throw new AssertionError("Missing synchronous native refill");
        for (int i=1;i<top.getContainerSize();i++) if (!top.getItem(i).isEmpty())
            throw new AssertionError("Extra native refill slot "+i);
        LOG.info("SOIL_REFILL_VISIBLE {}",item.getCount());
    }
    private boolean offhandPlacement(Soil.BlockChange change) {
        var target=change.blocks().stream().filter(b->b.z()==16 && b.y()==64 && (b.x()==19 || b.x()==23))
                .findFirst().orElse(null);
        if (target==null) return false;
        int x=target.x();
        if (!server.isSameThread() || !change.world().equals("minecraft:overworld") ||
                change.action()!=Soil.BlockAction.PLACE || !change.blocks().equals(List.of(
                        new Soil.BlockDelta(x,64,16,"minecraft:air","minecraft:glass",false))))
            throw new AssertionError("Native offhand placement context "+change);
        var player=Objects.requireNonNull(server.getPlayerList().getPlayer(change.player()));
        var off=player.getItemInHand(InteractionHand.OFF_HAND);
        var main=player.getItemInHand(InteractionHand.MAIN_HAND);
        if (!player.getGameProfile().getName().equals("SoilTester") || player.serverLevel()!=server.overworld() ||
                player.gameMode.getGameModeForPlayer()!=GameType.SURVIVAL ||
                !player.serverLevel().getBlockState(new BlockPos(x,64,16)).is(Blocks.GLASS) ||
                !main.is(Items.BRICKS) || main.getCount()!=1 || !off.is(Items.GLASS) || off.getCount()!=2 ||
                off.getTag()==null || off.getTag().getCompound("ForgeData").getInt("soilcheck")!=(x==19?17:31))
            throw new AssertionError("Wrong native placement state at "+x);
        if (x==19) {
            // Same registry key and count. Only the native identity and tag distinguish the replacement.
            var replacement=new ItemStack(Items.GLASS,2);
            var data=new CompoundTag();
            data.putInt("soilcheck",31);
            replacement.getOrCreateTag().put("ForgeData",data);
            player.setItemInHand(InteractionHand.OFF_HAND,replacement);
            LOG.info("SOIL_CALLBACK_SWAPPED_OFFHAND");
        } else {
            player.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.DIAMOND,3));
            LOG.info("SOIL_CALLBACK_SWAPPED_MAIN");
        }
        return false;
    }
    @SubscribeEvent public void starting(ServerStartingEvent event) {
        server=event.getServer();
        hopperArmed=null;
        firstAudienceExit=false;
        audienceCommand=null;
        dimensionConnection=null;
        teleporterUsed=false;
        endpoint=Soil.mod("soilcheck");
        if (Boolean.getBoolean("soilcheck.clicks")) {
            handPhase="READY";
            handPearls=null;
            endpoint.listen("handmonitor",this::handMonitor);
            endpoint.listen("hoppernested",this::nestedHopper);
            endpoint.listen("framenested",(sender,data)->{
                if (!server.isSameThread() || !sender.equals("plugin:soilwelcome"))
                    throw new AssertionError("Unexpected frame witness caller");
                var player=Objects.requireNonNull(server.getPlayerList().getPlayer(UUID.fromString(text(data))));
                return bytes(entityWitness.nestedRotation(player) ? "blocked" : "rotated");
            });
            endpoint.denyBlockChangesWhen(this::offhandPlacement);
            var samples=new HashMap<UUID,List<CompoundTag>>();
            endpoint.listen("menustacks",(sender,data)->{
                if (!server.isSameThread() || !sender.equals("plugin:soilinterop"))
                    throw new AssertionError("Unexpected menu fixture caller");
                var args=text(data).split(" ");
                var id=UUID.fromString(args[1]);
                var p=Objects.requireNonNull(server.getPlayerList().getPlayer(id));
                if (!p.getGameProfile().getName().equals("SoilTester") || p.isCreative() || p.isSpectator() ||
                        !(p.containerMenu instanceof net.minecraft.world.inventory.ChestMenu menu) ||
                        menu.getRowCount()!=3 || !args[0].equals("menuseed") && !menu.getCarried().isEmpty())
                    throw new AssertionError("Unexpected menu fixture session");
                var inv=p.getInventory();
                if (args[0].equals("menuwrite")) {
                    if (!DIMENSION_TESTER.equals(id) || server.usesAuthentication() || !"127.0.0.1".equals(server.getLocalIp()) ||
                            server.getPlayerList().isOp(p.getGameProfile()) || pendingWrite!=null || samples.containsKey(id) ||
                            !inv.isEmpty() || !p.inventoryMenu.getCarried().isEmpty()) throw new AssertionError("Unsafe inventory fixture");
                    menuWriteProbes=0;
                    pendingWrite=new InventoryWrite(p,menu,new ItemStack(Items.EMERALD,5),menu.getContainer().getItem(0));
                    return bytes("armed");
                }
                if (args[0].equals("menusplit") || args[0].equals("menurejoin")) {
                    var write=pendingWrite;
                    if (write==null || write.player()!=p || write.menu()!=menu || menuWriteProbes!=2 ||
                            inv.getItem(0)!=write.marker() || menu.getContainer().getItem(0)!=write.first() ||
                            !write.first().is(Items.AMETHYST_SHARD) || write.first().hasTag())
                        throw new AssertionError("Unexpected native split fixture");
                    var first=write.first();
                    var moved=inv.getItem(1);
                    if (args[0].equals("menusplit")) {
                        if (first.getCount()!=6 || !moved.isEmpty()) throw new AssertionError("Unsafe split");
                        inv.setItem(1,first.split(2)); // No setChanged on the source.
                        LOG.info("SOIL_MENU_INPLACE_SPLIT");
                        return bytes("split");
                    }
                    if (first.getCount()!=4 || !moved.is(Items.AMETHYST_SHARD) || moved.getCount()!=2 || moved.hasTag())
                        throw new AssertionError("Native split was overwritten");
                    first.grow(inv.removeItemNoUpdate(1).getCount());
                    menu.getContainer().setChanged();
                    LOG.info("SOIL_MENU_INPLACE_PRESERVED");
                    return bytes("restored");
                }
                if (args[0].equals("menuseed")) {
                    var write=pendingWrite;
                    if (write==null || write.player()!=p || write.menu()!=menu || inv.getItem(0)!=write.marker() ||
                            !write.marker().is(Items.EMERALD) || write.marker().getCount()!=5 || write.marker().hasTag())
                        throw new AssertionError("Reentrant Forge inventory write missing");
                    for (int i=1;i<inv.getContainerSize();i++) if (!inv.getItem(i).isEmpty())
                        throw new AssertionError("Partial inventory write in slot "+i);
                    if (menuWriteProbes!=2) throw new AssertionError("Expected two menu stack constructions, got "+menuWriteProbes);
                    var first=write.first();
                    if (menu.getCarried()!=first || !first.is(Items.AMETHYST_SHARD) || first.getCount()!=6 || first.hasTag())
                        throw new AssertionError("Rejected batch replaced the original native menu stack");
                    for (int i=0;i<menu.getContainer().getContainerSize();i++) if (!menu.getContainer().getItem(i).isEmpty())
                        throw new AssertionError("Partial native menu write in slot "+i);
                    pendingWrite=null;
                    menu.setCarried(ItemStack.EMPTY);
                    menu.getContainer().setItem(0,first);
                    LOG.info("SOIL_MENU_WRITE_PRESERVED");
                    inv.setItem(0,ItemStack.EMPTY);
                    LOG.info("SOIL_INVENTORY_WRITE_PRESERVED");
                    if (samples.containsKey(id) || !inv.isEmpty()) throw new AssertionError("Nonempty fixture player");
                    checkMenuCount(Items.HEART_OF_THE_SEA,1);
                    checkMenuCount(Items.PHANTOM_MEMBRANE,64);
                    var paper=new ItemStack(Items.PAPER,4);
                    var nested=new CompoundTag();
                    nested.putInt("",1);
                    paper.getOrCreateTag().put("custom",nested);
                    var gear=Objects.requireNonNull(ForgeRegistries.ITEMS.getValue(ResourceLocation.tryParse("soilcheck:gear")));
                    var granite=new ItemStack(Items.GRANITE,3);
                    if (granite.areCapsCompatible((net.minecraftforge.common.capabilities.CapabilityDispatcher)null))
                        throw new AssertionError("Missing granite capability");
                    var items=List.of(paper,new ItemStack(gear,3),granite);
                    var original=items.stream().map(item->item.save(new CompoundTag()).copy()).toList();
                    if (original.get(2).getCompound("ForgeCaps").getCompound("soilcheck:probe").getInt("value")!=17)
                        throw new AssertionError("Missing serialized capability");
                    if (!(menu.getContainer() instanceof net.minecraft.world.SimpleContainer top) ||
                            top.getContainerSize()!=27 || !top.getItem(1).isEmpty() || !top.getItem(2).isEmpty())
                        throw new AssertionError("Unexpected drag target container");
                    top.addListener(new net.minecraft.world.ContainerListener() {
                        private boolean observed;
                        @Override public void containerChanged(net.minecraft.world.Container changed) {
                            if (observed) return;
                            var first=changed.getItem(1);
                            var second=changed.getItem(2);
                            if (first.isEmpty() && second.isEmpty()) return;
                            observed=true;
                            // SimpleContainer is iterating its listeners. Queue removal even on
                            // the server thread, where execute() could run immediately.
                            server.tell(new net.minecraft.server.TickTask(server.getTickCount(),()->top.removeListener(this)));
                            if (!server.isSameThread() || changed!=top || p.containerMenu!=menu ||
                                    first.getItem()!=Items.AMETHYST_SHARD || first.getCount()!=3 ||
                                    second.getItem()!=Items.AMETHYST_SHARD || second.getCount()!=3 ||
                                    !menu.getCarried().isEmpty()) {
                                LOG.error("Native drag exposed slot 1 {}, slot 2 {} and cursor {}",
                                        first,second,menu.getCarried());
                                return;
                            }
                            LOG.info("SOIL_MENU_DRAG_COMMITTED");
                        }
                    });
                    samples.put(id,original);
                    if (!top.getItem(5).isEmpty()) throw new AssertionError("Expected an empty plugin slot");
                    // A Forge mod can also edit a live plugin inventory between clicks.
                    top.setItem(5,new ItemStack(Items.CLAY_BALL,3));
                    try {
                        top.setItem(5,new ItemStack(gear,3));
                        throw new AssertionError("Native-only item entered a plugin-owned menu");
                    } catch (UnsupportedOperationException expected) {}
                    for (int i=0;i<items.size();i++) inv.setItem(9+i,items.get(i));
                    menu.sendAllDataToRemote();
                    return bytes("installed");
                }
                if (!args[0].equals("menuclear")) throw new AssertionError("Unknown menu fixture");
                var original=Objects.requireNonNull(samples.get(id));
                var probe=menu.getContainer().getItem(5);
                if (!probe.is(Items.CLAY_BALL) || probe.getCount()!=3) throw new AssertionError("Lost native menu edit");
                menu.getContainer().setItem(5,ItemStack.EMPTY);
                for (int i=0;i<original.size();i++) if (!original.get(i).equals(inv.getItem(9+i).save(new CompoundTag())))
                    throw new AssertionError("A protected menu stack changed in slot "+i);
                for (int i=0;i<original.size();i++) inv.setItem(9+i,ItemStack.EMPTY);
                samples.remove(id);
                menu.sendAllDataToRemote();
                return bytes("intact");
            });
        }
        if (Boolean.getBoolean("soilcheck.clicks")) endpoint.denyBlockClicksWhen(click->{
            if (!click.block().equals("soilcheck:probe_block")) return false;
            if (!click.rightClick() && click.y()==64 && click.z()==-2 && (click.x()==5 || click.x()==6))
                return false; // The break rule verifies the actual target in this separate fixture.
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
    @SubscribeEvent public void stopped(ServerStoppedEvent event) {
        permissionPlayer=null;
        permissionLeft=false;
        hopperArmed=null;
        pendingHandCheck=null;
        handPearls=null;
        audienceCommand=null;
        dimensionConnection=null;
        endpoint=null;
        server=null;
    }
}

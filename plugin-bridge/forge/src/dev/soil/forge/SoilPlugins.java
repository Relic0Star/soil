package dev.soil.forge;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.soil.contract.Bridge;
import java.nio.file.Path;
import java.net.InetSocketAddress;
import java.util.concurrent.*;
import net.minecraft.core.UUIDUtil;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraftforge.event.entity.player.PlayerNegotiationEvent;
import java.util.*;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.*;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.server.*;
import net.minecraftforge.eventbus.api.*;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Dedicated server adapter. Never hands Minecraft objects to the plugin class path. */
@Mod("soilplugins")
public final class SoilPlugins {
    private static final Logger LOG=LoggerFactory.getLogger("SoilPlugins");
    private final ForgePermissions permissions=new ForgePermissions();
    private RuntimeRealm realm;
    private volatile Bridge runtime;
    private volatile ForgeHost host;
    private volatile Set<String> labels=Set.of();
    private volatile boolean accepting;
    private ThreadPoolExecutor logins;
    private record Click(ServerLevel world,net.minecraft.core.BlockPos pos,Bridge.StackData stack,boolean offHand) {}
    private final Map<UUID,Click> clicks=new HashMap<>();
    private final Set<String> unmapped=new HashSet<>();
    public SoilPlugins() {
        if (FMLEnvironment.dist==Dist.DEDICATED_SERVER) MinecraftForge.EVENT_BUS.register(this);
    }
    @SubscribeEvent(priority=EventPriority.HIGH)
    public void prepare(ServerAboutToStartEvent event) {
        if (runtime!=null) throw new IllegalStateException("Soil plugin runtime already running");
        try {
            Path root=FMLPaths.GAMEDIR.get().toRealPath();
            realm=RuntimeRealm.open(root);
            host=new ForgeHost(event.getServer(),root,permissions,this::commands);
            runtime=realm.create();
            permissions.start(host,runtime);
            runtime.start(host);
            logins=new ThreadPoolExecutor(2,4,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(128),r->{
                Thread t=new Thread(r,"Soil-Plugin-Login");
                t.setDaemon(true);
                t.setContextClassLoader(realm);
                return t;
            });
            logins.allowCoreThreadTimeOut(true);
        } catch (Throwable failure) {
            close();
            throw new IllegalStateException("Soil plugin bridge initialization failed",failure);
        }
    }
    @SubscribeEvent public void handler(PermissionGatherEvent.Handler e) { permissions.gatherHandler(e); }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void nodes(PermissionGatherEvent.Nodes e) { permissions.gatherNodes(e); }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void starting(ServerStartingEvent event) { if (runtime!=null) permissions.initialized(); }
    @SubscribeEvent(priority=EventPriority.HIGH)
    public void started(ServerStartedEvent event) {
        if (runtime==null) return;
        runtime.ready();
        PacketHooks.start(host,runtime);
        accepting=true;
        for (String line:runtime.status()) LOG.info("{}",line);
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void stopping(ServerStoppingEvent event) { close(); }
    @SubscribeEvent public void stopped(ServerStoppedEvent event) { close(); }
    private void close() {
        accepting=false;
        PacketHooks.stop();
        clicks.clear();
        unmapped.clear();
        labels=Set.of();
        try {
            if (logins!=null) {
                logins.shutdownNow();
                try { logins.awaitTermination(3,TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                logins=null;
            }
            if (runtime!=null) runtime.close();
        } catch (RuntimeException | LinkageError problem) {
            LOG.error("Plugin shutdown failed",problem);
        } finally {
            if (host!=null) {
                try { host.chunks.close(); }
                catch (RuntimeException | LinkageError failure) { LOG.error("Chunk queue shutdown failed",failure); }
            }
            permissions.stop();
            runtime=null;
            host=null;
            if (realm!=null) {
                try { realm.close(); } catch (Exception e) { LOG.error("Cannot close plugin API loader",e); }
                realm=null;
                LOG.info("Soil plugin runtime closed");
            }
        }
    }
    @SubscribeEvent public void tick(TickEvent.ServerTickEvent event) {
        if (accepting && event.getServer()==host.server) {
            if (event.phase==TickEvent.Phase.END) clicks.clear();
            else host.chunks.tick();
            if (accepting) runtime.tick(event.phase==TickEvent.Phase.START);
        }
    }
    private boolean active(ServerPlayer p) {
        var server=host;
        return accepting && server!=null && server.primary() && server.server==p.getServer();
    }
    @SubscribeEvent public void negotiate(PlayerNegotiationEvent event) {
        var bridge=runtime;
        var instance=host;
        var executor=logins;
        if (!accepting || bridge==null || instance==null || executor==null) return;
        var connection=event.getConnection();
        var profile=event.getProfile();
        if (!(connection.getRemoteAddress() instanceof InetSocketAddress remote)) return;
        String name=profile.getName();
        UUID id=profile.getId()!=null ? profile.getId() : UUIDUtil.createOfflinePlayerUUID(name);
        CompletableFuture<String> result;
        try {
            result=CompletableFuture.supplyAsync(()->bridge.preLogin(id,name,remote.getAddress()),executor);
        } catch (RejectedExecutionException full) { result=CompletableFuture.failedFuture(full); }
        event.enqueueWork(result.orTimeout(25,TimeUnit.SECONDS).handleAsync((reason,failure)->{
            if (failure!=null) LOG.error("Plugin pre-login check failed",failure);
            if (connection.isConnected() && (failure!=null || reason!=null || !accepting)) {
                var message=reason==null ? Component.literal("Login check unavailable") : Component.Serializer.fromJson(reason);
                if (connection.getPacketListener() instanceof ServerLoginPacketListenerImpl login) login.disconnect(message);
                else connection.disconnect(message);
            }
            return (Void)null;
        },instance.server));
    }
    @SubscribeEvent(priority=EventPriority.HIGH) public void join(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && active(p)) {
            PacketHooks.enter(p);
            host.login(p.getUUID());
            var remote=p.connection.getRemoteAddress();
            var address=remote instanceof InetSocketAddress socket ? socket.getAddress() : java.net.InetAddress.getLoopbackAddress();
            String denial=runtime.login(p.getUUID(),address);
            if (denial!=null) { host.kick(p.getUUID(),denial);return; }
            runtime.joined(p.getUUID());
        }
    }
    @SubscribeEvent public void quit(PlayerEvent.PlayerLoggedOutEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && active(p)) {
            if (!PacketHooks.leave(p)) return;
            clicks.remove(p.getUUID());
            try { runtime.quit(p.getUUID()); } finally { host.logout(p.getUUID()); }
        }
    }
    @SubscribeEvent public void dimension(PlayerEvent.PlayerChangedDimensionEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && active(p))
            runtime.changedWorld(p.getUUID(),e.getFrom().location().toString());
    }
    @SubscribeEvent public void respawn(PlayerEvent.PlayerRespawnEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && active(p)) runtime.respawn(p.getUUID());
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void chat(ServerChatEvent event) {
        var bridge=runtime;
        var instance=host;
        if (!accepting || bridge==null || instance==null || event.getPlayer().getServer()!=instance.server) return;
        // EssentialsChat reads live teams and permission contexts. Its listeners
        // run at the native broadcast on the owner, after Forge decoration.
        if (bridge.primaryChat() && !bridge.locked(event.getPlayer().getUUID())) return;
        try {
            var answer=bridge.chat(event.getPlayer().getUUID(),event.getRawText(),Component.Serializer.toJson(event.getMessage()));
            if (answer.cancelled() || !accepting || bridge!=runtime) event.setCanceled(true);
            else if (answer.message()!=null)
                event.setMessage(Objects.requireNonNull(Component.Serializer.fromJson(answer.message())));
        } catch(RuntimeException | LinkageError failure) {
            event.setCanceled(true);
            LOG.error("Unable to process plugin chat event",failure);
        }
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void mode(PlayerEvent.PlayerChangeGameModeEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && active(p) && e.getNewGameMode()!=e.getCurrentGameMode() &&
                runtime.gameMode(p.getUUID(),e.getNewGameMode().getName())) e.setCanceled(true);
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void protectPickup(net.minecraftforge.event.entity.player.EntityItemPickupEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && active(player) && runtime.locked(player.getUUID()))
            event.setCanceled(true);
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void protectExperience(net.minecraftforge.event.entity.player.PlayerXpEvent.PickupXp event) {
        if (event.getEntity() instanceof ServerPlayer player && active(player) && runtime.locked(player.getUUID()))
            event.setCanceled(true);
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void protectDamage(net.minecraftforge.event.entity.living.LivingAttackEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && active(player) && runtime.locked(player.getUUID()) ||
                event.getSource().getEntity() instanceof ServerPlayer attacker && active(attacker) && runtime.locked(attacker.getUUID()))
            event.setCanceled(true);
    }
    private boolean supported(String name) {
        if (name.startsWith("minecraft:")) return true;
        if (unmapped.add(name)) LOG.warn("Leaving {} to Forge. No Bukkit Material exists for this registry entry.",name);
        return false;
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void breaking(BlockEvent.BreakEvent e) {
        if (!(e.getPlayer() instanceof ServerPlayer p) || !active(p) || !(e.getLevel() instanceof ServerLevel level)) return;
        if (!supported(BuiltInRegistries.BLOCK.getKey(e.getState().getBlock()).toString())) return;
        var result=runtime.breaking(p.getUUID(),ForgeHost.at(level,e.getPos()),e.getExpToDrop());
        if (result.cancelled()) e.setCanceled(true);
        else e.setExpToDrop(result.experience());
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void rightClick(PlayerInteractEvent.RightClickBlock e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !active(p) || !(e.getLevel() instanceof ServerLevel level) ||
                !runtime.interestedInPlace()) return;
        clicks.put(p.getUUID(),new Click(level,e.getPos().immutable(),ForgeHost.stackData(e.getItemStack()),
                e.getHand()==net.minecraft.world.InteractionHand.OFF_HAND));
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void placing(BlockEvent.EntityPlaceEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !active(p) || !(e.getLevel() instanceof ServerLevel level) ||
                !runtime.interestedInPlace()) return;
        var click=clicks.remove(p.getUUID());
        // Synthetic Forge events have no clicked block or interaction hand. Do not
        // fabricate one or attach a stale right click from an unrelated action.
        if (click==null || click.world()!=level || click.pos().distManhattan(e.getPos())>1 ||
                !supported(click.stack().key())) return;
        var snapshots=e instanceof BlockEvent.EntityMultiPlaceEvent multi ?
                multi.getReplacedBlockSnapshots() : List.of(e.getBlockSnapshot());
        var replaced=new ArrayList<Bridge.Replaced>();
        for (var snapshot:snapshots) {
            var old=snapshot.getReplacedBlock();
            if (snapshot.getLevel()!=level || !supported(BuiltInRegistries.BLOCK.getKey(old.getBlock()).toString()) ||
                    !supported(BuiltInRegistries.BLOCK.getKey(snapshot.getCurrentBlock().getBlock()).toString())) return;
            replaced.add(new Bridge.Replaced(ForgeHost.at(level,snapshot.getPos()),ForgeHost.describe(old)));
        }
        if (!replaced.isEmpty() && runtime.place(new Bridge.Placement(p.getUUID(),replaced,
                ForgeHost.at(level,click.pos()),click.stack(),click.offHand()))) e.setCanceled(true);
    }
    @SubscribeEvent(priority=EventPriority.LOW)
    public void preprocess(CommandEvent event) {
        var parsed=event.getParseResults();
        var source=parsed.getContext().getSource();
        if (!(source.getEntity() instanceof ServerPlayer p) || !active(p)) return;
        String line=parsed.getReader().getString();
        if (line.startsWith("/")) line=line.substring(1);
        var result=runtime.commandLine(p.getUUID(),line);
        if (result.cancelled()) event.setCanceled(true);
        else if (!result.message().equals(line))
            event.setParseResults(source.getServer().getCommands().getDispatcher().parse(result.message(),source));
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void reload(RegisterCommandsEvent e) { register(e.getDispatcher(),labels); }
    private void commands(Set<String> names) {
        labels=Set.copyOf(names);
        register(host.server.getCommands().getDispatcher(),labels);
        for (var p:host.server.getPlayerList().getPlayers()) host.server.getCommands().sendCommands(p);
    }
    private Bridge.Sender sender(CommandSourceStack source) {
        if (source.getEntity() instanceof ServerPlayer p)
            return new Bridge.Sender(p.getUUID(),line->source.sendSystemMessage(Component.literal(line)),source.hasPermission(4));
        // A command block or an arbitrary non-player entity is not the server console.
        if (source.source!=source.getServer() || !source.hasPermission(4) || source.getEntity()!=null) return null;
        return new Bridge.Sender(null,line->source.sendSystemMessage(Component.literal(line)),true);
    }
    private boolean permitted(CommandSourceStack source,String label) {
        var instance=host;
        if (instance==null || !instance.primary() || source.getServer()!=instance.server || !labels.contains(label)) return false;
        var who=sender(source);
        return who!=null && runtime.allowed(who.player(),who.admin(),label);
    }
    private int execute(CommandSourceStack source,String label,String[] args) {
        if (!permitted(source,label)) return 0;
        return runtime.command(sender(source),label,args) ? 1 : 0;
    }
    private void register(CommandDispatcher<CommandSourceStack> dispatcher,Set<String> names) {
        for (String name:names) {
            if (dispatcher.getRoot().getChild(name)!=null) continue;
            dispatcher.register(Commands.literal(name)
                .requires(source->permitted(source,name))
                .executes(ctx->execute(ctx.getSource(),name,new String[0]))
                .then(Commands.argument("pluginArgs",StringArgumentType.greedyString())
                    .suggests((ctx,builder)->{
                        if (!permitted(ctx.getSource(),name)) return builder.buildFuture();
                        String rest=builder.getRemaining();
                        var target=builder.createOffset(builder.getStart()+rest.lastIndexOf(' ')+1);
                        for (String result:runtime.complete(sender(ctx.getSource()),name,rest.split(" +",-1)))
                            target.suggest(result);
                        return target.buildFuture();
                    })
                    .executes(ctx->execute(ctx.getSource(),name,
                            StringArgumentType.getString(ctx,"pluginArgs").trim().split(" +")))));
        }
    }
}

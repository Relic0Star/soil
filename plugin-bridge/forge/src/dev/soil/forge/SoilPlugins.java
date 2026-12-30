package dev.soil.forge;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.soil.contract.Bridge;
import dev.soil.contract.QuietShutdown;
import java.nio.file.Path;
import java.net.InetSocketAddress;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.properties.ChestType;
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
    private final QuietShutdown quiet=new QuietShutdown();
    private final AtomicLong admissions=new AtomicLong();
    private long stopTick;
    private boolean saving;
    private LoginPool logins;
    // A client can disconnect while an async pre-login listener is still running.
    // Account for the actual executor task, even if its future times out in the queue.
    private static final class LoginPool extends ThreadPoolExecutor {
        private final AtomicInteger jobs=new AtomicInteger();
        LoginPool(ThreadFactory factory) {
            super(2,4,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(128),factory);
            allowCoreThreadTimeOut(true);
        }
        @Override public void execute(Runnable task) {
            jobs.incrementAndGet();
            try {
                super.execute(()->{
                    try { task.run(); }
                    finally { jobs.decrementAndGet(); }
                });
            } catch (RuntimeException | Error failure) {
                jobs.decrementAndGet();
                throw failure;
            }
        }
    }
    private record Click(ServerLevel world,net.minecraft.core.BlockPos pos,net.minecraft.core.BlockPos adjacent,
                         net.minecraft.world.item.ItemStack original,Bridge.StackData stack,boolean offHand) {}
    private final Map<UUID,Click> clicks=new HashMap<>();
    private record OpenDouble(ChestMenu menu,BlockPos target) {}
    private final Map<UUID,BlockPos> doubleTargets=new HashMap<>();
    private final Map<UUID,OpenDouble> doubleMenus=new HashMap<>();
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
            logins=new LoginPool(r->{
                Thread t=new Thread(r,"Soil-Plugin-Login");
                t.setDaemon(true);
                t.setContextClassLoader(realm);
                return t;
            });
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
        quiet.cancel();
        PacketHooks.stop();
        clicks.clear();
        doubleTargets.clear();
        doubleMenus.clear();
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
            if (event.phase==TickEvent.Phase.END) { clicks.clear();doubleTargets.clear(); }
            else host.chunks.tick();
            if (accepting) runtime.tick(event.phase==TickEvent.Phase.START);
        }
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void chestOpened(net.minecraftforge.event.entity.player.PlayerContainerEvent.Open event) {
        if (!(event.getEntity() instanceof ServerPlayer p) || !active(p)) return;
        var id=p.getUUID();
        var target=doubleTargets.remove(id);
        doubleMenus.remove(id);
        if (target!=null && event.getContainer() instanceof ChestMenu menu && menu.getClass()==ChestMenu.class &&
                menu.getRowCount()==6) doubleMenus.put(id,new OpenDouble(menu,target));
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void chestClosed(net.minecraftforge.event.entity.player.PlayerContainerEvent.Close event) {
        if (!(event.getEntity() instanceof ServerPlayer p) || !active(p)) return;
        var open=doubleMenus.get(p.getUUID());
        if (open!=null && open.menu()==event.getContainer()) doubleMenus.remove(p.getUUID());
        else open=null;
        if (!runtime.interestedInChestClose() || runtime.locked(p.getUUID())) return;
        try { host.fireChestClose(runtime,p,event.getContainer(),open==null ? null : open.target()); }
        catch (RuntimeException | LinkageError failure) { LOG.warn("Cannot dispatch chest close",failure); }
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
        admissions.incrementAndGet();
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
            admissions.incrementAndGet();
            clearInteraction(p.getUUID());
            PacketHooks.enter(p);
            host.login(p.getUUID());
            var remote=p.connection.getRemoteAddress();
            var address=remote instanceof InetSocketAddress socket ? socket.getAddress() : java.net.InetAddress.getLoopbackAddress();
            String denial=runtime.login(p.getUUID(),address);
            if (denial!=null) { host.kick(p.getUUID(),denial);return; }
            runtime.joined(p.getUUID());
        }
    }
    private void clearInteraction(UUID id) {
        clicks.remove(id);
        doubleTargets.remove(id);
        doubleMenus.remove(id);
    }
    @SubscribeEvent public void quit(PlayerEvent.PlayerLoggedOutEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && active(p)) {
            if (!PacketHooks.leave(p)) return;
            clearInteraction(p.getUUID());
            try { runtime.quit(p.getUUID()); } finally { host.logout(p.getUUID()); }
        }
    }
    @SubscribeEvent public void dimension(PlayerEvent.PlayerChangedDimensionEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && active(p)) {
            clearInteraction(p.getUUID());
            runtime.changedWorld(p.getUUID(),e.getFrom().location().toString());
        }
    }
    @SubscribeEvent public void respawn(PlayerEvent.PlayerRespawnEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && active(p)) {
            clearInteraction(p.getUUID());
            runtime.respawn(p.getUUID());
        }
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void chat(ServerChatEvent event) {
        var bridge=runtime;
        var instance=host;
        if (!accepting || bridge==null || instance==null || event.getPlayer().getServer()!=instance.server) return;
        // Reject locked clients before any chat listener. Other plugin
        // callbacks run once after the Forge decorator resolves, or on the
        // owner during native broadcast for plugins reading live teams.
        if (!bridge.locked(event.getPlayer().getUUID())) return;
        event.setCanceled(true);
        try {
            bridge.chat(event.getPlayer().getUUID(),event.getRawText(),Component.Serializer.toJson(event.getMessage()));
        } catch (RuntimeException | LinkageError failure) {
            LOG.error("Unable to reject unauthenticated chat",failure);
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
    private boolean supported(net.minecraft.world.level.block.Block block) {
        if (host.vanillaBlock(block)) return true;
        String name=BuiltInRegistries.BLOCK.getKey(block).toString();
        if (unmapped.add(name)) LOG.warn("Leaving {} to Forge. No lossless Bukkit adapter for this registry entry.",name);
        return false;
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void breaking(BlockEvent.BreakEvent e) {
        if (!(e.getPlayer() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || !online(p,level) || !supported(e.getState().getBlock())) return;
        var result=runtime.breaking(p.getUUID(),ForgeHost.at(level,e.getPos()),e.getExpToDrop());
        if (result.cancelled()) e.setCanceled(true);
        else e.setExpToDrop(result.experience());
    }
    private boolean online(ServerPlayer player,ServerLevel world) {
        return active(player) && player.level()==world && host.find(player.getUUID())==player && !player.isRemoved();
    }
    private Bridge.UseResult interact(PlayerInteractEvent event,ServerPlayer player,ServerLevel world,
                                      Event.Result block,Event.Result item,Bridge.Hit hit) {
        var pos=event.getPos();
        var original=new Bridge.UseResult(Bridge.Use.valueOf(block.name()),Bridge.Use.valueOf(item.name()));
        if (runtime.locked(player.getUUID())) return Bridge.UseResult.DENIED;
        if (!runtime.interestedInInteract() || event.getFace()==null || !world.isInWorldBounds(pos)
                || !world.hasChunkAt(pos)) return original;
        var state=world.getBlockState(pos);
        var target=state.getBlock();
        var held=event.getItemStack();
        var origin=player.position();
        var change=new Bridge.Interaction(player.getUUID(),ForgeHost.at(world,pos),
                BuiltInRegistries.BLOCK.getKey(target).toString(),!host.vanillaBlock(target),event.getFace().name(),
                host.stackData(held),event.getHand()==net.minecraft.world.InteractionHand.OFF_HAND,
                hit,original);
        var result=runtime.interact(change);
        // Forge 47.4.32 caches the right-click target and original stack before
        // this event, but builds the use context from the current hand afterwards.
        // Preserve a listener's replacement without acting on either stale value.
        if (!online(player,world) || !world.hasChunkAt(pos) || world.getBlockState(pos)!=state
                || event.getItemStack()!=held || (!origin.equals(player.position()) && !player.canReachRaw(pos,1.5)))
            return Bridge.UseResult.DENIED;
        return result;
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public void leftClick(PlayerInteractEvent.LeftClickBlock e) {
        if (e.getAction()!=PlayerInteractEvent.LeftClickBlock.Action.START
                || !(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || !online(p,level)) return;
        clicks.remove(p.getUUID());
        if (e.isCanceled() || !runtime.interestedInInteract() && !runtime.locked(p.getUUID())) return;
        // In 47.4.32 the left-click hook precedes the game mode's reach test.
        if (!p.canReachRaw(e.getPos(),1.5)) return;
        var use=interact(e,p,level,e.getUseBlock(),e.getUseItem(),null);
        // Forge's mining path does not consult getUseItem(), even in creative.
        // A new veto on use of the tool must also stop this START.
        if (use.cancelled() || use.item()==Bridge.Use.DENY && e.getUseItem()!=Event.Result.DENY) {
            e.setCanceled(true);
            if (online(p,level) && level.hasChunkAt(e.getPos()))
                p.connection.send(new net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket(level,e.getPos()));
            return;
        }
        e.setUseBlock(Event.Result.valueOf(use.block().name()));
        e.setUseItem(Event.Result.valueOf(use.item().name()));
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public void rightClick(PlayerInteractEvent.RightClickBlock e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || !online(p,level)) return;
        var id=p.getUUID();
        clicks.remove(id);
        doubleTargets.remove(id);
        if (e.isCanceled()) return;
        if (runtime.interestedInInteract() || runtime.locked(id)) {
            var pos=e.getPos();
            var point=e.getHitVec().getLocation();
            var hit=new Bridge.Hit(point.x-pos.getX(),point.y-pos.getY(),point.z-pos.getZ());
            var use=interact(e,p,level,e.getUseBlock(),e.getUseItem(),hit);
            // Spectator menu handling precedes the Forge getUseBlock() check.
            if (use.cancelled() || p.isSpectator() && use.block()==Bridge.Use.DENY) {
                e.setCanceled(true);
                e.setCancellationResult(net.minecraft.world.InteractionResult.FAIL);
                return;
            }
            e.setUseBlock(Event.Result.valueOf(use.block().name()));
            e.setUseItem(Event.Result.valueOf(use.item().name()));
        }
        // A CompoundContainer exposes membership, but no public accessor for its halves.
        // Bind the clicked position to the actual menu in Open and verify both identities in Close.
        if (runtime.interestedInChestClose() && level.hasChunkAt(e.getPos())) {
            var state=level.getBlockState(e.getPos());
            if ((state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST)) &&
                    state.getValue(ChestBlock.TYPE)!=ChestType.SINGLE) doubleTargets.put(id,e.getPos().immutable());
        }
        if (e.getUseItem()==Event.Result.DENY || !runtime.interestedInPlace()) return;
        // Re-read the hand after listeners. Keep only the stack which can now
        // reach Forge's actual placement, never the mutable event copy.
        var against=e.getPos().immutable();
        if (e.getFace()==null || !level.isInWorldBounds(against) || !level.hasChunkAt(against)
                || !host.vanillaBlock(level.getBlockState(against).getBlock())) return;
        var item=e.getItemStack();
        var held=host.stackData(item);
        if (held.nativeOnly() || held.amount()<=0) return;
        clicks.put(id,new Click(level,against,against.relative(e.getFace()),item,held,
                e.getHand()==net.minecraft.world.InteractionHand.OFF_HAND));
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public void placing(BlockEvent.EntityPlaceEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || !online(p,level)) return;
        var click=clicks.remove(p.getUUID());
        if (e.isCanceled() || !runtime.interestedInPlace()) return;
        // Synthetic Forge events have no clicked block or interaction hand. Do not
        // fabricate one or attach a stale right click from an unrelated action.
        if (click==null || click.world()!=level || !click.pos().equals(e.getPos())
                && !click.adjacent().equals(e.getPos())) return;
        // Forge restores the original quantity and tag before it publishes
        // EntityPlaceEvent. Do not reuse an earlier click after a hand change.
        var held=click.offHand() ? p.getOffhandItem() : p.getMainHandItem();
        if (held!=click.original() || !click.stack().equals(host.stackData(held))) return;
        var snapshots=e instanceof BlockEvent.EntityMultiPlaceEvent multi ?
                multi.getReplacedBlockSnapshots() : List.of(e.getBlockSnapshot());
        var replaced=new ArrayList<Bridge.Replaced>();
        for (var snapshot:snapshots) {
            var old=snapshot.getReplacedBlock();
            if (snapshot.getLevel()!=level || !supported(old.getBlock()) ||
                    !supported(snapshot.getCurrentBlock().getBlock())) return;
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
    @SubscribeEvent public void tagsUpdated(TagsUpdatedEvent event) {
        var instance=host;
        var bridge=runtime;
        if (!accepting || instance==null || bridge==null ||
                event.getUpdateCause()!=TagsUpdatedEvent.UpdateCause.SERVER_DATA_LOAD) return;
        // Vanilla applies the reload on the server executor. Also keep a mod-posted
        // event on a resource worker away from both the registries and plugin state.
        Runnable apply=()->{
            if (accepting && host==instance && instance.server.registryAccess()==event.getRegistryAccess())
                bridge.tagsUpdated();
        };
        if (instance.primary()) apply.run(); else instance.server.execute(apply);
    }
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
    private boolean localConsole(CommandSourceStack source) {
        var instance=host;
        return accepting && instance!=null && instance.primary() && source.getServer()==instance.server &&
                source.source==instance.server && source.getEntity()==null && source.hasPermission(4) &&
                !instance.inPluginDispatch();
    }
    private boolean empty(net.minecraft.server.MinecraftServer server) {
        if (!server.isRunning() || server.isStopped() || server.getPlayerCount()!=0 ||
                logins==null || logins.jobs.get()!=0) return false;
        var connections=server.getConnection().getConnections();
        synchronized (connections) {
            for (var c:connections) if (c.isConnecting() || c.isConnected()) return false;
        }
        return true;
    }
    private static int reply(CommandSourceStack source,String message,boolean ok) {
        source.sendSystemMessage(Component.literal("Soil safe stop: "+message));
        return ok ? 1 : 0;
    }
    private int safeStop(CommandSourceStack source,String input,String action) {
        if (!localConsole(source) || !input.strip().equals("soilsafestop "+action)) return 0;
        if (action.equals("status"))
            return reply(source,saving ? "saving" : quiet.waiting() ? "waiting" : "idle",true);
        if (saving) return reply(source,"rejected busy",false);
        if (action.equals("cancel")) return reply(source,quiet.cancel() ? "cancelled" : "idle",true);
        if (quiet.waiting()) return reply(source,"already waiting",false);
        var server=source.getServer();
        long generation=admissions.get();
        if (logins!=null && logins.jobs.get()!=0) return reply(source,"rejected busy (pre-login)",false);
        if (!empty(server) || !runtime.channelsIdle()) return reply(source,"rejected busy",false);
        saving=true;
        try {
            reply(source,"saving",true);
            if (!server.saveEverything(false,true,true)) return reply(source,"save failed",false);
        } catch (RuntimeException failure) {
            LOG.error("Soil safe stop: save failed",failure);
            return reply(source,"save failed",false);
        } finally { saving=false; }
        if (!localConsole(source) || !empty(server) || admissions.get()!=generation || !runtime.channelsIdle())
            return reply(source,"cancelled busy",false);
        quiet.begin(stopTick,System.nanoTime(),generation);
        return reply(source,"waiting",true);
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void finishQuietStop(TickEvent.ServerTickEvent event) {
        var server=event.getServer();
        if (event.phase!=TickEvent.Phase.END || !accepting || host.server!=server) return;
        stopTick++;
        if (!quiet.waiting()) return;
        long generation=admissions.get(),now=System.nanoTime();
        var result=quiet.step(stopTick,now,generation,empty(server),runtime::tryQuiesce);
        if (result==QuietShutdown.State.READY) {
            boolean halted=false;
            try {
                // Netty appends to this synchronized list. No waiting or saving while holding its lock.
                synchronized (server.getConnection().getConnections()) {
                    if (accepting && generation==admissions.get() && empty(server)) {
                        server.halt(false);
                        halted=true;
                    }
                }
            } finally { if (!halted) runtime.resumeChannels(); }
            if (halted) LOG.info("Soil safe stop: shutdown ticks={} elapsedMs={}",quiet.ticks(stopTick),quiet.elapsedMillis(now));
            else LOG.info("Soil safe stop: cancelled busy");
        } else if (result==QuietShutdown.State.CANCELLED) LOG.info("Soil safe stop: cancelled busy");
        else if (result==QuietShutdown.State.EXPIRED) LOG.info("Soil safe stop: cancelled timeout");
    }
    private void register(CommandDispatcher<CommandSourceStack> dispatcher,Set<String> names) {
        if (dispatcher.getRoot().getChild("soilsafestop")==null) {
            var root=Commands.literal("soilsafestop").requires(this::localConsole);
            for (var action:List.of("start","status","cancel"))
                root.then(Commands.literal(action).executes(ctx->safeStop(ctx.getSource(),ctx.getInput(),action)));
            dispatcher.register(root);
        }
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

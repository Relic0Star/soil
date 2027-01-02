package dev.soil.forge;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.soil.api.Soil;
import dev.soil.contract.Bridge;
import dev.soil.contract.QuietShutdown;
import java.nio.file.Path;
import java.net.InetSocketAddress;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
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
import net.minecraftforge.common.util.BlockSnapshot;
import net.minecraftforge.common.util.FakePlayer;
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
                         net.minecraft.world.item.ItemStack original,Bridge.StackData stack,boolean offHand,
                         boolean bukkit) {}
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
            host.menus.bridge=runtime;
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
                try { host.menus.clear(); }
                catch (RuntimeException | LinkageError failure) { LOG.error("Menu shutdown failed",failure); }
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
            if (accepting && event.phase==TickEvent.Phase.END) PacketHooks.flushCommands();
        }
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void chestClosed(net.minecraftforge.event.entity.player.PlayerContainerEvent.Close event) {
        if (!(event.getEntity() instanceof ServerPlayer p)) return;
        if (event.getContainer() instanceof ForgeMenus.PluginMenu) {
            var current=host;
            if (current!=null && current.primary() && current.server==p.getServer())
                current.menus.closed(p,event.getContainer());
            return;
        }
        if (!active(p)) return;
        if (!runtime.interestedInChestClose() || runtime.locked(p.getUUID())) return;
        try { host.fireChestClose(runtime,p,event.getContainer()); }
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
            host.login(p);
            var remote=p.connection.getRemoteAddress();
            var address=remote instanceof InetSocketAddress socket ? socket.getAddress() : java.net.InetAddress.getLoopbackAddress();
            String denial=runtime.login(p.getUUID(),address);
            if (host==null || !host.ownsSession(p)) return;
            if (denial!=null) { host.kick(p.getUUID(),denial);return; }
            PacketHooks.refreshCommands(p);
            runtime.joined(p.getUUID());
        }
    }
    private void clearInteraction(UUID id) {
        clicks.remove(id);
    }
    @SubscribeEvent public void quit(PlayerEvent.PlayerLoggedOutEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && active(p)) {
            if (!PacketHooks.leave(p)) return;
            clearInteraction(p.getUUID());
            try { runtime.quit(p.getUUID()); } finally { host.logout(p); }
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
            PacketHooks.refreshCommands(p);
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
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public void breaking(BlockEvent.BreakEvent e) {
        BreakDrops.observe(e);
        if (e.isCanceled() || !(e.getPlayer() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || p instanceof FakePlayer || !online(p,level)) return;
        boolean nativeRules=runtime.interestedInChanges(p.getUUID());
        if (!nativeRules && !runtime.interestedInBreak() && !runtime.locked(p.getUUID())) return;
        var pos=e.getPos().immutable();
        var state=e.getState();
        var action=new Action(p,level,InteractionHand.MAIN_HAND);
        if (loadedBlock(level,pos)!=state || !action.connected() ||
                nativeRules && (denyChange(p,level,Soil.BlockAction.BREAK,List.of(delta(pos,state,null))) ||
                        !action.current() || !pos.equals(e.getPos()) || loadedBlock(level,pos)!=state)) {
            e.setCanceled(true);
            return;
        }
        if (!supported(state.getBlock())) return;
        var result=runtime.breaking(p.getUUID(),ForgeHost.at(level,pos),e.getExpToDrop());
        // Forge caches the old state but removes the block at the current position.
        if (result.cancelled() || !action.current() || !pos.equals(e.getPos()) || loadedBlock(level,pos)!=state)
            e.setCanceled(true);
        else {
            e.setExpToDrop(result.experience());
            if (!result.dropItems()) BreakDrops.suppress(e);
        }
    }
    static BlockState loadedBlock(ServerLevel level,BlockPos pos) {
        if (!level.isInWorldBounds(pos)) return null;
        var chunk=level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4);
        return chunk==null ? null : chunk.getBlockState(pos);
    }
    private Soil.BlockDelta delta(BlockPos pos,BlockState before,BlockState after) {
        var blocks=BuiltInRegistries.BLOCK;
        return new Soil.BlockDelta(pos.getX(),pos.getY(),pos.getZ(),blocks.getKey(before.getBlock()).toString(),
                after==null ? null : blocks.getKey(after.getBlock()).toString(),
                !host.vanillaBlock(before.getBlock()) || after!=null && !host.vanillaBlock(after.getBlock()));
    }
    private boolean denyChange(ServerPlayer player,ServerLevel level,Soil.BlockAction action,List<Soil.BlockDelta> blocks) {
        return runtime.denyChange(new Soil.BlockChange(player.getUUID(),ForgeHost.key(level),action,List.copyOf(blocks)));
    }
    // A synchronous callback may move or retire a player, replace the hand or
    // even reconnect the same UUID. Only the original action may continue.
    private final class Action {
        final Bridge bridge=runtime;
        final ServerPlayer player;
        final ServerLevel level;
        final net.minecraft.server.network.ServerGamePacketListenerImpl connection;
        final net.minecraft.world.phys.Vec3 origin;
        final net.minecraft.world.level.GameType mode;
        final int slot;
        final InteractionHand hand;
        final net.minecraft.world.item.ItemStack held;
        final Bridge.StackData stack;
        final net.minecraft.nbt.CompoundTag nativeTag;
        Action(ServerPlayer player,ServerLevel level,InteractionHand hand) {
            this.player=player;
            this.level=level;
            this.hand=hand;
            connection=player.connection;
            origin=player.position();
            mode=player.gameMode.getGameModeForPlayer();
            slot=player.getInventory().selected;
            held=player.getItemInHand(hand);
            stack=host.stackData(held);
            // Native-only tags are intentionally absent from StackData. Keep
            // the local copy inside Forge for the duration of the callback.
            nativeTag=stack.nativeOnly() && held.getTag()!=null ? held.getTag().copy() : null;
        }
        boolean connected() {
            return runtime==bridge && connection!=null && player.connection==connection && connection.player==player &&
                    connection.isAcceptingMessages() && online(player,level) && player.isAlive();
        }
        boolean current() {
            return connected() && origin.equals(player.position()) && mode==player.gameMode.getGameModeForPlayer() &&
                    (hand==InteractionHand.OFF_HAND || slot==player.getInventory().selected) &&
                    player.getItemInHand(hand)==held && stack.equals(host.stackData(held)) &&
                    (!stack.nativeOnly() || Objects.equals(nativeTag,held.getTag()));
        }
    }
    private boolean online(ServerPlayer player,ServerLevel world) {
        return active(player) && player.level()==world && host.find(player.getUUID())==player && !player.isRemoved();
    }
    private Bridge.UseResult interact(PlayerInteractEvent event,ServerPlayer player,ServerLevel world,
                                      Event.Result block,Event.Result item,Bridge.Hit hit) {
        var pos=event.getPos().immutable();
        var original=new Bridge.UseResult(Bridge.Use.valueOf(block.name()),Bridge.Use.valueOf(item.name()));
        if (runtime.locked(player.getUUID())) return Bridge.UseResult.DENIED;
        if (!runtime.interestedInInteract(player.getUUID()) || event.getFace()==null) return original;
        var state=loadedBlock(world,pos);
        if (state==null) return original;
        var target=state.getBlock();
        var action=new Action(player,world,event.getHand());
        if (!action.connected() || action.held!=event.getItemStack()) return Bridge.UseResult.DENIED;
        var change=new Bridge.Interaction(player.getUUID(),ForgeHost.at(world,pos),
                BuiltInRegistries.BLOCK.getKey(target).toString(),!host.vanillaBlock(target),event.getFace().name(),
                action.stack,event.getHand()==InteractionHand.OFF_HAND,
                hit,original);
        var result=runtime.interact(change);
        // Forge 47.4.32 caches the right-click target and original stack before
        // this event, but builds the use context from the current hand afterwards.
        // Preserve a listener's replacement without acting on either stale value.
        if (!action.current() || !pos.equals(event.getPos()) || loadedBlock(world,pos)!=state ||
                event.getItemStack()!=action.held)
            return Bridge.UseResult.DENIED;
        return result;
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public void leftClick(PlayerInteractEvent.LeftClickBlock e) {
        if (e.getAction()!=PlayerInteractEvent.LeftClickBlock.Action.START
                || !(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || !online(p,level)) return;
        clicks.remove(p.getUUID());
        if (e.isCanceled() || !runtime.interestedInInteract(p.getUUID()) && !runtime.locked(p.getUUID())) return;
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
        if (e.isCanceled()) return;
        if (runtime.interestedInInteract(id) || runtime.locked(id)) {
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
        boolean nativeRules=runtime.interestedInChanges(id);
        if (e.getUseItem()==Event.Result.DENY || !nativeRules && !runtime.interestedInPlace()) return;
        // Re-read the hand after listeners. Keep only the stack which can now
        // reach Forge's actual placement, never the mutable event copy.
        var against=e.getPos().immutable();
        var target=loadedBlock(level,against);
        if (e.getFace()==null || target==null) return;
        var item=e.getItemStack();
        var held=host.stackData(item);
        boolean bukkit=!held.nativeOnly() && host.vanillaBlock(target.getBlock()) && runtime.interestedInPlace();
        if (held.amount()<=0 || !bukkit && !nativeRules) return;
        clicks.put(id,new Click(level,against,against.relative(e.getFace()),item,held,
                e.getHand()==InteractionHand.OFF_HAND,bukkit));
    }
    private static List<BlockSnapshot> placementSnapshots(BlockEvent.EntityPlaceEvent event) {
        return event instanceof BlockEvent.EntityMultiPlaceEvent multi ?
                multi.getReplacedBlockSnapshots() : List.of(event.getBlockSnapshot());
    }
    private record Target(BlockState before,BlockState observed) {}
    private static boolean unchanged(ServerLevel level,List<BlockSnapshot> snapshots,BlockPos[] positions,
                                     Map<BlockPos,Target> targets) {
        if (snapshots.size()!=positions.length) return false;
        for (int i=0;i<positions.length;i++) {
            var snapshot=snapshots.get(i);
            if (snapshot.getLevel()!=level || !positions[i].equals(snapshot.getPos())) return false;
        }
        for (var entry:targets.entrySet())
            if (loadedBlock(level,entry.getKey())!=entry.getValue().observed()) return false;
        return true;
    }
    @SubscribeEvent(priority=EventPriority.LOWEST,receiveCanceled=true)
    public void placing(BlockEvent.EntityPlaceEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || p instanceof FakePlayer || !online(p,level)) return;
        var click=clicks.remove(p.getUUID());
        if (e.isCanceled()) return;
        boolean nativeRules=runtime.interestedInChanges(p.getUUID());
        // Synthetic Forge events have no clicked block or interaction hand.
        // Match the real click before a rule can replace the player's hand.
        boolean matched=click!=null && click.world()==level &&
                (click.pos().equals(e.getPos()) || click.adjacent().equals(e.getPos()));
        if (!matched && !nativeRules) return;
        var action=new Action(p,level,matched && click.offHand() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND);
        // Forge restores the original quantity and tag before EntityPlaceEvent.
        matched=matched && action.held==click.original() && action.stack.equals(click.stack());
        boolean bukkit=matched && click.bukkit() && runtime.interestedInPlace();
        if (!bukkit && !nativeRules) return;
        // Synthetic events do not tell us a hand. Protect both while the
        // rule runs, but never fabricate a Bukkit placement from that guess.
        var other=matched ? null : new Action(p,level,action.hand==InteractionHand.MAIN_HAND ?
                InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND);
        if (!action.connected() || denyPlacement(action,other,placementSnapshots(e),nativeRules,bukkit ? click : null))
            e.setCanceled(true);
    }
    private boolean denyPlacement(Action action,Action other,List<BlockSnapshot> snapshots,boolean nativeRules,Click click) {
        if (snapshots.isEmpty()) return true;
        var level=action.level;
        // One use can write a position repeatedly. Keep the original list for
        // Forge rollback and Bukkit, but only one final state per native cell.
        var targets=new LinkedHashMap<BlockPos,Target>();
        var positions=new BlockPos[snapshots.size()];
        for (int i=0;i<positions.length;i++) {
            var snapshot=snapshots.get(i);
            if (snapshot.getLevel()!=level) return true;
            var pos=positions[i]=snapshot.getPos().immutable();
            if (targets.containsKey(pos)) continue;
            var state=loadedBlock(level,pos);
            if (state==null) return true;
            targets.put(pos,new Target(snapshot.getReplacedBlock(),state));
        }
        try (var pending=host.new PendingPlacement(level,targets.keySet())) {
            if (nativeRules) {
                var blocks=new ArrayList<Soil.BlockDelta>(targets.size());
                for (var entry:targets.entrySet()) {
                    var target=entry.getValue();
                    // A pre-write event such as Frost Walker exposes no reliable replacement.
                    blocks.add(delta(entry.getKey(),target.before(),
                            target.before()==target.observed() ? null : target.observed()));
                }
                if (denyChange(action.player,level,Soil.BlockAction.PLACE,blocks) || !action.current() ||
                        other!=null && !other.current() ||
                        !unchanged(level,snapshots,positions,targets)) return true;
            }
            if (click==null) return false;
            var replaced=new ArrayList<Bridge.Replaced>(positions.length);
            for (int i=0;i<positions.length;i++) {
                var old=snapshots.get(i).getReplacedBlock();
                var state=targets.get(positions[i]).observed();
                if (!supported(old.getBlock()) || !supported(state.getBlock())) return false;
                replaced.add(new Bridge.Replaced(ForgeHost.at(level,positions[i]),ForgeHost.describe(old)));
            }
            return runtime.place(new Bridge.Placement(action.player.getUUID(),replaced,ForgeHost.at(level,click.pos()),
                    click.stack(),click.offHand())) || !action.current() || !unchanged(level,snapshots,positions,targets);
        }
    }
    @SubscribeEvent(priority=EventPriority.LOW)
    public void preprocess(CommandEvent event) {
        var parsed=event.getParseResults();
        var source=parsed.getContext().getSource();
        if (!(source.getEntity() instanceof ServerPlayer p) || p instanceof FakePlayer || !active(p)) return;
        // A mod can keep ParseResults after logout or respawn. Its UUID may
        // already point to another player object by the time it is executed.
        if (!PacketHooks.currentPlayer(p)) { event.setCanceled(true);return; }
        // The packet and performPrefixedCommand already removed the user's
        // leading slash. A remaining slash belongs to the literal (e.g. //set).
        String line=parsed.getReader().getString();
        var result=runtime.commandLine(p.getUUID(),line);
        if (result.cancelled() || !PacketHooks.currentPlayer(p)) event.setCanceled(true);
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
        // A command filter can disconnect another viewer during this loop.
        for (var p:List.copyOf(host.server.getPlayerList().getPlayers())) {
            if (host.find(p.getUUID())==p && p.connection!=null && p.connection.player==p &&
                    p.connection.isAcceptingMessages()) host.server.getCommands().sendCommands(p);
        }
    }
    private Bridge.Sender sender(CommandSourceStack source) {
        if (source.getEntity() instanceof ServerPlayer p) {
            if (!PacketHooks.currentPlayer(p)) return null;
            return new Bridge.Sender(p.getUUID(),line->source.sendSystemMessage(Component.literal(line)),source.hasPermission(4));
        }
        // A command block or an arbitrary non-player entity is not the server console.
        if (source.source!=source.getServer() || !source.hasPermission(4) || source.getEntity()!=null) return null;
        return new Bridge.Sender(null,line->source.sendSystemMessage(Component.literal(line)),true);
    }
    private Bridge.Sender permitted(CommandSourceStack source,String label) {
        var instance=host;
        if (instance==null || !instance.primary() || source.getServer()!=instance.server || !labels.contains(label)) return null;
        var who=sender(source);
        if (who==null || !runtime.allowed(who.player(),who.admin(),label)) return null;
        if (source.getEntity() instanceof ServerPlayer p && !PacketHooks.currentPlayer(p)) return null;
        return who;
    }
    private int execute(CommandSourceStack source,String label,String[] args) {
        var who=permitted(source,label);
        return who!=null && runtime.command(who,label,args) ? 1 : 0;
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
        if (action.equals("status")) {
            if (saving || !quiet.waiting()) return reply(source,saving ? "saving" : "idle",true);
            return reply(source,"waiting ticks="+quiet.ticks(stopTick)+" elapsedMs="+quiet.elapsedMillis(System.nanoTime())+
                    " snapshot="+runtime.shutdownBlocker(),true);
        }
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
    // Literal names alone cannot distinguish a plugin root from a native
    // command that already occupied the same name at registration.
    interface PluginRequirement extends java.util.function.Predicate<CommandSourceStack> {}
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
                .requires((PluginRequirement)source->permitted(source,name)!=null)
                .executes(ctx->execute(ctx.getSource(),name,new String[0]))
                .then(Commands.argument("pluginArgs",StringArgumentType.greedyString())
                    .suggests((ctx,builder)->{
                        var who=permitted(ctx.getSource(),name);
                        if (who==null) return builder.buildFuture();
                        String rest=builder.getRemaining();
                        var target=builder.createOffset(builder.getStart()+rest.lastIndexOf(' ')+1);
                        for (String result:runtime.complete(who,name,rest.split(" +",-1)))
                            target.suggest(result);
                        return target.buildFuture();
                    })
                    .executes(ctx->execute(ctx.getSource(),name,
                            StringArgumentType.getString(ctx,"pluginArgs").trim().split(" +")))));
        }
    }
}

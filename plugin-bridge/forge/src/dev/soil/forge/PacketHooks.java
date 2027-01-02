package dev.soil.forge;

import dev.soil.contract.Bridge;
import java.util.concurrent.CompletableFuture;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.LazyOptional;

/** Per dedicated-server lifetime. Do not touch a world from the network thread. */
public final class PacketHooks {
    private static volatile PacketHooks current;
    private final ForgeHost host;
    private final Bridge runtime;
    private final ForgeHands hands;
    private EntityPacket interaction;
    private final Set<ItemFrame> changingFrames=Collections.newSetFromMap(new IdentityHashMap<>());
    private final NativeTransactions storage;
    private final NativeHoppers hoppers;
    private final boolean protect;
    private final Map<UUID,Integer> corrections=new HashMap<>();
    private final Map<ServerGamePacketListenerImpl,Boolean> moves=new IdentityHashMap<>();
    private record PendingTree(ServerPlayer player,boolean retry,boolean deferred) {
        PendingTree(ServerPlayer player,boolean retry) { this(player,retry,false); }
    }
    private final Map<ServerGamePacketListenerImpl,PendingTree> commandRefreshes=new LinkedHashMap<>();
    private ServerPlayer retrying;
    private final Map<UUID,ServerGamePacketListenerImpl> sessions=new java.util.concurrent.ConcurrentHashMap<>();
    private PacketHooks(ForgeHost host,Bridge runtime) {
        this.host=host;
        this.runtime=runtime;
        this.hands=new ForgeHands(host,runtime);
        this.storage=new NativeTransactions(host,runtime);
        this.hoppers=new NativeHoppers(host,runtime);
        this.protect=runtime.loginProtection();
    }
    static void start(ForgeHost host,Bridge runtime) { current=new PacketHooks(host,runtime); }
    static void stop() { current=null; }
    private boolean admittedPlayer(ServerPlayer player) {
        var listener=player.connection;
        // During Forge's death clone the discarded player still owns both the
        // listener and the UUID entry. Neither actor represents a usable session.
        return activeSession(listener) && !player.isRemoved() && listener.player==player && listener.isAcceptingMessages() &&
                host.find(player.getUUID())==player && runtime.commandSession(player.getUUID());
    }
    static boolean currentPlayer(ServerPlayer player) {
        var hooks=current;
        return hooks!=null && !(player instanceof FakePlayer) && hooks.admittedPlayer(player);
    }

    private static final class EntityPacket {
        final ServerGamePacketListenerImpl listener;
        final ServerPlayer player;
        final ServerboundInteractPacket.Handler handler;
        Entity target;
        ArmorStand stand;
        ItemFrame display;
        ItemStack frameHand;
        InteractionHand hand;
        Vec3 hit;
        boolean entered,swapping,invoking;
        EntityPacket(ServerGamePacketListenerImpl listener,ServerboundInteractPacket.Handler handler) {
            this.listener=listener;
            this.player=listener.player;
            this.handler=handler;
        }
    }
    public static void entityPacket(ServerGamePacketListenerImpl listener,ServerboundInteractPacket packet,
                                    ServerboundInteractPacket.Handler handler) {
        var hooks=current;
        if (hooks==null || !hooks.host.primary() || listener.player instanceof FakePlayer || listener.player.isSpectator()) {
            packet.dispatch(handler);
            return;
        }
        var id=listener.player.getUUID();
        if (!hooks.runtime.interestedInEntityUse(id,false) && !hooks.runtime.interestedInEntityUse(id,true) &&
                !hooks.runtime.interestedInStandManipulation(id) && !hooks.runtime.interestedInFrameChange(id)) {
            packet.dispatch(handler);
            return;
        }
        var previous=hooks.interaction;
        hooks.interaction=new EntityPacket(listener,handler);
        try {
            packet.dispatch(handler);
        } finally {
            hooks.interaction=previous;
        }
    }
    public static boolean armEntity(ServerboundInteractPacket.Handler handler,Entity target) {
        var hooks=current;
        if (hooks==null || !hooks.host.primary()) return true;
        var frame=hooks.interaction;
        if (frame==null || frame.handler!=handler || !ForgeHands.supportedTarget(target)) return true;
        if (!hooks.admittedPlayer(frame.player) || hooks.runtime.locked(frame.player.getUUID()) ||
                frame.listener.player!=frame.player || frame.player.connection!=frame.listener ||
                frame.player.level()!=target.level() || !frame.player.isAlive() || !target.isAlive()) return false;
        frame.target=target;
        return true;
    }
    public static InteractionResult useEntity(Player actor,Entity target,InteractionHand hand,Vec3 hit) {
        var hooks=current;
        var frame=hooks!=null && hooks.host.primary() ? hooks.interaction : null;
        if (frame==null || frame.player!=actor || frame.target!=target) frame=null;
        else frame.target=null; // Consume before Forge listeners can re-enter Player.interactOn.
        var decision=hit==null ? ForgeHooks.onInteractEntity(actor,target,hand) :
                ForgeHooks.onInteractEntityAt(actor,target,hit,hand);
        if (decision!=null || frame==null) return decision;
        if (current!=hooks || frame.player.connection!=frame.listener || !hooks.admittedPlayer(frame.player) ||
                hooks.runtime.locked(frame.player.getUUID())) return InteractionResult.FAIL;
        if (hooks.runtime.interestedInEntityUse(actor.getUUID(),hit!=null) &&
                hooks.hands.denyEntityUse(frame.player,target,hand,hit,null)) return InteractionResult.FAIL;
        if (hit!=null && target instanceof ArmorStand stand && hooks.runtime.interestedInStandManipulation(actor.getUUID())) {
            frame.stand=stand;
            frame.hand=hand;
            frame.hit=hit;
        } else if (hit==null && target instanceof ItemFrame display && hooks.runtime.interestedInFrameChange(actor.getUUID())) {
            frame.display=display;
            frame.hand=hand;
        }
        return null;
    }
    private static EntityPacket framePacket(Player actor,Entity target,InteractionHand hand) {
        if (!(target instanceof ItemFrame)) return null;
        var hooks=current;
        var frame=hooks!=null && hooks.host.primary() ? hooks.interaction : null;
        return frame!=null && frame.display==target && frame.player==actor && frame.hand==hand ? frame : null;
    }
    public static ItemStack copyInteractionHand(ItemStack held,Player actor,Entity target,InteractionHand hand) {
        var frame=framePacket(actor,target,hand);
        if (frame==null || frame.invoking) return held.copy();
        // Copying Forge capabilities can re-enter interactOn before the packet reaches its target.
        frame.display=null;
        var copy=held.copy();
        frame.frameHand=held;
        frame.display=(ItemFrame)target;
        return copy;
    }
    public static InteractionResult interactTarget(Entity target,Player actor,InteractionHand hand) {
        var frame=framePacket(actor,target,hand);
        if (frame==null) return target.interact(actor,hand);
        var hooks=current;
        var display=frame.display;
        if (hooks==null || frame.invoking || frame.frameHand==null || !hooks.changingFrames.add(display))
            return InteractionResult.FAIL;
        // A synchronous callback can use a different hand or actor on this same frame.
        frame.display=null;
        try {
            if (actor.getItemInHand(hand)!=frame.frameHand || !currentPlayer(frame.player) ||
                    frame.player.connection!=frame.listener) return InteractionResult.FAIL;
            frame.display=display;
            frame.invoking=true;
            return target.interact(actor,hand);
        } finally {
            hooks.changingFrames.remove(display);
            frame.display=null;
            frame.frameHand=null;
            frame.invoking=false;
        }
    }
    public static boolean enterFrame(ItemFrame target,Player actor,InteractionHand hand) {
        var hooks=current;
        if (hooks==null || !hooks.host.primary()) return true;
        var frame=framePacket(actor,target,hand);
        if (frame==null || !frame.invoking) return !hooks.changingFrames.contains(target);
        if (frame.entered) return false;
        frame.entered=true;
        return true;
    }
    public static boolean denyFrameWrite(ItemFrame target,Player actor,InteractionHand hand,boolean place) {
        var frame=framePacket(actor,target,hand);
        if (frame==null || !frame.entered) return false;
        var held=frame.frameHand;
        frame.frameHand=null;
        var hooks=current;
        return held==null || hooks==null || frame.player.connection!=frame.listener || !hooks.admittedPlayer(frame.player) ||
                actor.getItemInHand(hand)!=held || target.getItem().isEmpty()!=place ||
                hooks.hands.denyFrameChange(frame.player,target,hand,place);
    }
    private static EntityPacket standPacket(ArmorStand stand,Player actor,InteractionHand hand) {
        var hooks=current;
        var frame=hooks!=null && hooks.host.primary() ? hooks.interaction : null;
        return frame!=null && frame.stand==stand && frame.player==actor && frame.hand==hand ? frame : null;
    }
    public static boolean enterStand(ArmorStand stand,Player actor,Vec3 hit,InteractionHand hand) {
        var frame=standPacket(stand,actor,hand);
        if (frame==null) return true;
        // A nested call with another hit must not consume the outer swap's permission.
        if (frame.swapping) return false;
        if (frame.hit!=hit) return true;
        if (frame.entered) return false;
        frame.entered=true;
        return true;
    }
    public static void standSwap(ArmorStand stand,Player actor,Vec3 hit,InteractionHand hand,boolean active) {
        var frame=standPacket(stand,actor,hand);
        if (frame!=null && frame.entered && frame.hit==hit) frame.swapping=active;
    }
    public static boolean denyStandWrite(ArmorStand stand,Player actor,EquipmentSlot slot,ItemStack held,InteractionHand hand) {
        var frame=standPacket(stand,actor,hand);
        if (frame==null || !frame.swapping) return false;
        frame.swapping=false;
        var hooks=current;
        // Forge can call into a mod while resolving the equipment slot.
        return hooks==null || frame.player.connection!=frame.listener || !hooks.admittedPlayer(frame.player) ||
                actor.getItemInHand(hand)!=held || hooks.hands.denyEntityUse(frame.player,stand,hand,frame.hit,slot);
    }
    // A native transfer sends the permission level before installing the
    // destination level. Authentication listeners can likewise request a
    // refresh before later listeners finish changing grants. Keep the native
    // permission notification and rebuild only the command tree at tick end.
    public static void deferCommands(ServerPlayer player) {
        var hooks=current;
        if (hooks==null || player instanceof FakePlayer || !hooks.host.primary() ||
                player.getServer()!=hooks.host.server || !hooks.admittedPlayer(player)) return;
        var pending=hooks.commandRefreshes.get(player.connection);
        boolean retry=pending!=null && pending.player()==player && pending.retry();
        hooks.commandRefreshes.put(player.connection,new PendingTree(player,retry,true));
    }
    private boolean deferred(ServerPlayer player) {
        var pending=commandRefreshes.get(player.connection);
        return pending!=null && pending.player()==player && pending.deferred();
    }
    private boolean invalidated(ServerPlayer player) {
        if (!deferred(player)) return false;
        // A transfer started inside the merge or a plugin callback. Reject this
        // graph and bound re-entry exactly as for a permission-level change.
        if (retrying==player) commandRefreshes.remove(player.connection);
        else commandRefreshes.put(player.connection,new PendingTree(player,true,true));
        return true;
    }
    // PlayerList sends the first tree before installing the player in the UUID
    // map. Respawn also sends one before listener.player points at the replacement.
    public static boolean skipCommandTree(ServerPlayer player) {
        var hooks=current;
        if (hooks==null || player instanceof FakePlayer || !hooks.host.primary() ||
                player.getServer()!=hooks.host.server) return false;
        if (hooks.runtime.filteringCommands(player.getUUID()) || hooks.deferred(player)) return true;
        if (hooks.admittedPlayer(player)) return false;
        // Even without listeners, bridge command requirements depend on the
        // exact admitted player. Building now would omit every plugin root.
        var listener=player.connection;
        if (listener!=null && listener.isAcceptingMessages() && !player.isRemoved())
            hooks.commandRefreshes.put(listener,new PendingTree(player,false));
        return true;
    }
    public static boolean filterCommandTree(ServerPlayer player,com.mojang.brigadier.tree.RootCommandNode<?> root) {
        var hooks=current;
        if (hooks==null || player instanceof FakePlayer || !hooks.host.primary() ||
                player.getServer()!=hooks.host.server) return false;
        var listener=player.connection;
        if (hooks.invalidated(player)) return true;
        var pending=hooks.commandRefreshes.get(listener);
        if (pending!=null && pending.player()==player) hooks.commandRefreshes.remove(listener);
        if (!hooks.admittedPlayer(player)) return true;
        if (!hooks.protect && !hooks.runtime.interestedInCommandSend()) return false;
        var id=player.getUUID();
        var profile=player.getGameProfile();
        var server=hooks.host.server;
        int level=server.getProfilePermissions(profile);
        boolean op=server.getPlayerList().isOp(profile);
        var labels=new LinkedHashSet<String>();
        for (var child:root.getChildren()) labels.add(child.getName());
        var visible=hooks.runtime.visibleCommands(id,labels);
        if (current!=hooks || player.connection!=listener || !hooks.admittedPlayer(player) ||
                hooks.invalidated(player)) return true;
        if (level!=server.getProfilePermissions(profile) || op!=server.getPlayerList().isOp(profile)) {
            // The merged graph was built under different permissions. A second
            // change invalidates the retry too, without starting a refresh loop.
            if (hooks.retrying!=player) hooks.commandRefreshes.put(listener,new PendingTree(player,true));
            return true;
        }
        // This is the packet's private graph. Removing root edges keeps
        // redirects intact and never changes command execution or permission.
        root.getChildren().removeIf(child->!visible.contains(child.getName()));
        return false;
    }
    static void refreshCommands(ServerPlayer player) {
        var hooks=current;
        if (hooks!=null && (hooks.protect || hooks.runtime.interestedInCommandSend()) &&
                hooks.sessions.get(player.getUUID())==player.connection)
            hooks.commandRefreshes.putIfAbsent(player.connection,new PendingTree(player,false));
    }
    static void flushCommands() {
        var hooks=current;
        if (hooks==null) return;
        // A callback can request another tree or disconnect a different player.
        // Drop the entry before dispatch and bound work on a busy login tick.
        int limit=Math.min(4,hooks.commandRefreshes.size());
        while (limit-->0 && current==hooks && !hooks.commandRefreshes.isEmpty()) {
            var listener=hooks.commandRefreshes.keySet().iterator().next();
            var pending=hooks.commandRefreshes.remove(listener);
            var player=pending.player();
            if (player.connection!=listener || !hooks.admittedPlayer(player)) continue;
            hooks.retrying=pending.retry() ? player : null;
            try { hooks.host.server.getCommands().sendCommands(player); }
            catch (RuntimeException | LinkageError failure) {
                org.slf4j.LoggerFactory.getLogger("SoilPlugins").warn("Deferred command refresh failed",failure);
            } finally { hooks.retrying=null; }
        }
    }
    public static List<ServerPlayer> sleepParticipants(List<ServerPlayer> players) {
        var hooks=current;
        return hooks!=null && hooks.host.primary() ? hooks.host.sleepParticipants(players) : players;
    }
    static boolean trackBreak() {
        var hooks=current;
        return hooks!=null && hooks.host.primary() && hooks.runtime.interestedInBreak();
    }
    // Explicitly trusted dimension workers never enter the synchronous Bukkit runtime.
    private static PacketHooks onServer(Level level) {
        var hooks=current;
        return hooks!=null && hooks.host.primary() && level instanceof ServerLevel serverLevel &&
                serverLevel.getServer()==hooks.host.server ? hooks : null;
    }
    // A normal FAIL holder may still cause ServerPlayerGameMode to write the old
    // stack into a slot edited by a plugin. This marker belongs to just one call.
    private static final class BucketRejected extends InteractionResultHolder<ItemStack> {
        BucketRejected(ItemStack current) { super(InteractionResult.FAIL,current); }
    }
    public static InteractionResultHolder<ItemStack> rejectedBucket(Player player,InteractionHand hand) {
        return new BucketRejected(player.getItemInHand(hand));
    }
    public static boolean rejectedBucket(InteractionResultHolder<?> result) { return result instanceof BucketRejected; }
    public static boolean denyBucket(Level level,Player actor,InteractionHand hand,ItemStack original,
                                      BlockHitResult hit,BlockPos affected,boolean fill) {
        var hooks=onServer(level);
        if (hooks==null || !(actor instanceof ServerPlayer player) || actor instanceof FakePlayer ||
                !hooks.runtime.interestedInBucket(player.getUUID(),fill) || !hooks.admittedPlayer(player)) return false;
        return hooks.hands.denyBucket(player,(ServerLevel)level,hand,original,hit,affected,fill);
    }
    public static boolean denyPush(Level level,BlockPos pos,BlockState state,HopperBlockEntity hopper) {
        var hooks=onServer(level);
        return hooks!=null && hopper.getClass()==HopperBlockEntity.class &&
                (stale(hopper,level,pos,state) || hooks.hoppers.denyMove((ServerLevel)level,hopper,true));
    }
    public static boolean denyPull(Level level,Hopper hopper) {
        var hooks=onServer(level);
        return hooks!=null && hopper.getClass()==HopperBlockEntity.class &&
                hooks.hoppers.denyMove((ServerLevel)level,(HopperBlockEntity)hopper,false);
    }
    public static boolean denyHopperPickup(Level level,Container container,ItemEntity item) {
        if (container.getClass()!=HopperBlockEntity.class) return false;
        var hooks=onServer(level);
        return hooks!=null && hooks.hoppers.denyPickup((ServerLevel)level,(HopperBlockEntity)container,item);
    }
    public static List<ItemEntity> hopperCandidates(Level level,Hopper hopper,List<ItemEntity> items) {
        if (items.size()<2 || hopper.getClass()!=HopperBlockEntity.class) return items;
        var hooks=onServer(level);
        if (hooks==null || !hooks.runtime.interestedInHopperPickup()) return items;
        // A ground stack can intersect both suction boxes. One scan must not
        // retry the same entity after its listener vetoed and unregistered.
        var seen=Collections.newSetFromMap(new IdentityHashMap<ItemEntity,Boolean>());
        var candidates=new ArrayList<ItemEntity>(items.size());
        for (var item:items) if (item.getClass()!=ItemEntity.class || seen.add(item)) candidates.add(item);
        return candidates;
    }
    public static boolean removedHopper(Level level,HopperBlockEntity hopper) {
        var hooks=onServer(level);
        return hooks!=null && hopper.getClass()==HopperBlockEntity.class &&
                !NativeStorage.loadedIdentity(hooks.host,(ServerLevel)level,hopper);
    }
    public static boolean staleHopper(Level level,BlockPos pos,BlockState state,HopperBlockEntity hopper) {
        return onServer(level)!=null && hopper.getClass()==HopperBlockEntity.class && stale(hopper,level,pos,state);
    }
    private static boolean stale(HopperBlockEntity hopper,Level level,BlockPos pos,BlockState state) {
        return hopper.isRemoved() || hopper.getLevel()!=level || hopper.getBlockState()!=state ||
                !pos.equals(hopper.getBlockPos());
    }
    public interface CachedChest {
        CompoundContainer soil$resolvedPair(Direction side,LazyOptional<?> actual);
    }
    public interface PickupSource {
        UUID soil$pickupTarget();
        UUID soil$pickupThrower();
        int soil$pickupDelay();
    }
    public enum Selection { NATIVE, WATCH, CANCEL }
    public static Selection select(ServerGamePacketListenerImpl listener,int slot) {
        var hooks=current;
        var player=listener.player;
        if (hooks==null || player instanceof FakePlayer || !hooks.host.primary() ||
                !hooks.runtime.interestedInHeld(player.getUUID()) || player.getInventory().getClass()!=Inventory.class)
            return Selection.NATIVE;
        return !hooks.activeSession(listener) || hooks.hands.denyHeld(player,slot) ? Selection.CANCEL : Selection.WATCH;
    }
    public static boolean stopForSelection(ServerPlayer player,boolean watched) {
        var hooks=current;
        if (watched && hooks!=null && player.isUsingItem() && hooks.activeSession(player.connection))
            return hooks.hands.stopForSelection(player);
        player.stopUsingItem();
        return false;
    }
    public static boolean denyDrop(ServerPlayer player,boolean all) {
        var hooks=current;
        if (hooks==null || player instanceof FakePlayer || !hooks.host.primary() ||
                !hooks.runtime.interestedInDrop(player.getUUID()) || player.getInventory().getClass()!=Inventory.class) return false;
        return !hooks.activeSession(player.connection) || hooks.hands.denyDrop(player,all);
    }
    public static net.minecraftforge.event.entity.living.LivingSwapItemsEvent.Hands swapHands(
            ServerGamePacketListenerImpl listener,net.minecraft.world.entity.LivingEntity actor) {
        var hooks=current;
        if (hooks==null || !(actor instanceof ServerPlayer player) || player instanceof FakePlayer ||
                !hooks.host.primary() || !hooks.runtime.interestedInSwap(player.getUUID()) ||
                player.getInventory().getClass()!=Inventory.class)
            return net.minecraftforge.common.ForgeHooks.onLivingSwapHandItems(actor);
        if (listener.player!=player || !hooks.activeSession(listener)) return ForgeHands.cancelled(player);
        return hooks.hands.swap(player);
    }
    // A hand action may be in flight while a window opens. Chest menus
    // broadcast the hotbar but have no offhand slot. Send the committed value
    // after both native writes, only to the same active player.
    public static void afterSwap(ServerGamePacketListenerImpl listener) {
        var hooks=current;
        if (hooks==null || !hooks.activeSession(listener)) return;
        var player=listener.player;
        if (player.containerMenu==player.inventoryMenu || player instanceof FakePlayer ||
                player.getInventory().getClass()!=Inventory.class || !listener.isAcceptingMessages() ||
                hooks.host.find(player.getUUID())!=player || hooks.runtime.locked(player.getUUID())) return;
        listener.send(new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(-2,0,
                Inventory.SLOT_OFFHAND,player.getOffhandItem()));
    }
    public static boolean staleTouch(Player actor,ItemEntity entity) {
        var hooks=current;
        if (hooks==null || !(actor instanceof ServerPlayer player) || player instanceof FakePlayer ||
                !hooks.host.primary() || !hooks.runtime.interestedInPickup() ||
                player.getInventory().getClass()!=Inventory.class) return false;
        if (player.isSpectator() || !player.isAlive() || player.level()!=entity.level() ||
                hooks.host.find(player.getUUID())!=player) return true;
        var vehicle=player.getVehicle();
        var bounds=player.getBoundingBox();
        // Match the two vanilla search volumes, including the ridden entity.
        var reach=vehicle!=null && !vehicle.isRemoved() ?
                bounds.minmax(vehicle.getBoundingBox()).inflate(1,0,1) : bounds.inflate(1,0.5,1);
        return !reach.intersects(entity.getBoundingBox());
    }
    public static int postPickup(ItemEntity entity,Player actor) {
        var hooks=current;
        if (hooks==null || !(actor instanceof ServerPlayer player) || actor instanceof FakePlayer ||
                !hooks.host.primary() || !hooks.runtime.interestedInPickup() || entity.getClass()!=ItemEntity.class ||
                player.getInventory().getClass()!=Inventory.class)
            return net.minecraftforge.event.ForgeEventFactory.onItemPickup(entity,actor);
        return ForgePickups.post(player,entity);
    }
    public static boolean collect(ItemEntity entity,Inventory inventory,ItemStack stack,Player actor,PickupSource source) {
        var hooks=current;
        if (hooks==null || !(actor instanceof ServerPlayer player) || actor instanceof FakePlayer ||
                !hooks.host.primary()) return inventory.add(stack);
        if (hooks.runtime.locked(player.getUUID())) return false;
        if (!hooks.runtime.interestedInPickup() || entity.getClass()!=ItemEntity.class ||
                inventory.getClass()!=Inventory.class) return inventory.add(stack);
        return ForgePickups.collect(hooks.host,hooks.runtime,player,inventory,entity,stack,source);
    }
    static void enter(ServerPlayer player) {
        var hooks=current;
        if (hooks!=null) hooks.sessions.put(player.getUUID(),player.connection);
    }
    static boolean leave(ServerPlayer player) {
        var hooks=current;
        if (hooks==null) return true;
        var id=player.getUUID();
        if (!hooks.sessions.remove(id,player.connection)) return !hooks.protect && !hooks.sessions.containsKey(id);
        hooks.corrections.remove(id);
        hooks.commandRefreshes.remove(player.connection);
        return true;
    }
    static final ResourceKey<ChatType> FORMATTED=ResourceKey.create(Registries.CHAT_TYPE,
            new ResourceLocation("soilplugins","formatted"));
    // Bind to the exact decorator future already carried through Forge's
    // chat chain. Identical messages and out-of-order completions cannot
    // take one another's viewers. No text-keyed queue or timeout is needed.
    private static final class Prepared extends CompletableFuture<Component> {
        final PacketHooks owner;
        final ServerGamePacketListenerImpl source;
        final Map<UUID,ServerGamePacketListenerImpl> online;
        final String raw;
        volatile Bridge.Chat result;
        Prepared(PacketHooks owner,ServerPlayer player,String raw) {
            this.owner=owner;
            source=player.connection;
            online=Map.copyOf(owner.sessions);
            this.raw=raw;
        }
    }
    public static CompletableFuture<Component> decorate(ChatDecorator decorator,ServerPlayer player,Component input) {
        var hooks=current;
        if (hooks==null || hooks.runtime.primaryChat()) return decorator.decorate(player,input);
        var id=player.getUUID();
        var prepared=new Prepared(hooks,player,input.getString());
        var original=decorator.decorate(player,input);
        original.whenCompleteAsync((content,error)->{
            if (error!=null) { prepared.completeExceptionally(error);return; }
            if (content==null || current!=hooks || hooks.sessions.get(id)!=prepared.source ||
                    prepared.online.get(id)!=prepared.source || hooks.runtime.locked(id)) {
                prepared.complete(null);
                return;
            }
            var answer=hooks.runtime.chat(id,prepared.raw,Component.Serializer.toJson(content));
            prepared.result=answer;
            prepared.complete(answer.cancelled()?null:content);
        },net.minecraft.Util.backgroundExecutor()).exceptionally(error->{
            prepared.completeExceptionally(error);
            return null;
        });
        return prepared;
    }

    public static void broadcast(net.minecraft.server.players.PlayerList players,PlayerChatMessage message,
            ServerPlayer player,ChatType.Bound type,CompletableFuture<?> decoration) {
        var hooks=current;
        if (hooks==null) {
            if (!(decoration instanceof Prepared)) players.broadcastChatMessage(message,player,type);
            return;
        }
        var id=player.getUUID();
        if (!hooks.host.primary() || hooks.host.server.getPlayerList()!=players ||
                players.getPlayer(id)!=player || hooks.sessions.get(id)!=player.connection ||
                hooks.runtime.locked(id)) return;
        try {
            Bridge.Chat chat;
            Map<UUID,ServerGamePacketListenerImpl> online;
            if (decoration instanceof Prepared ready) {
                if (ready.owner!=hooks || ready.source!=player.connection || ready.result==null ||
                        !ready.raw.equals(message.signedContent())) return;
                chat=ready.result;
                online=ready.online;
            } else if (hooks.runtime.primaryChat()) {
                online=Map.copyOf(hooks.sessions);
                chat=hooks.runtime.chat(id,message.signedContent(),Component.Serializer.toJson(message.decoratedContent()));
            } else return;
            if (chat.cancelled() || current!=hooks || players.getPlayer(id)!=player || hooks.runtime.locked(id)) return;
            if (chat.message()!=null) message=message.withUnsignedContent(
                    Objects.requireNonNull(Component.Serializer.fromJson(chat.message())));
            if (chat.formatted()) type=ChatType.bind(FORMATTED,player);
            else if (chat.display()!=null) type=ChatType.bind(ChatType.CHAT,player.level().registryAccess(),
                    Objects.requireNonNull(Component.Serializer.fromJson(chat.display())));
            ChatDelivery.send(players,message,player,type,chat.targets(),online);
        } catch (RuntimeException | LinkageError failure) {
            org.slf4j.LoggerFactory.getLogger("SoilPlugins").error("Unable to deliver plugin chat",failure);
        }
    }
    public static boolean restricted(ServerGamePacketListenerImpl listener) {
        var hooks=current;
        if (hooks==null || !hooks.protect) return false;
        // This check may be reached by Netty before vanilla resubmits a packet.
        // The gate consults the published connection identity and AuthMe cache only.
        var player=listener.player;
        return player==null || hooks.sessions.get(player.getUUID())!=listener || hooks.runtime.locked(player.getUUID());
    }
    // These three hooks are after vanilla's packet-thread check. An old plugin window
    // must never fall through to a vanilla transfer after disconnect or shutdown.
    private static boolean pluginMenu(ServerGamePacketListenerImpl listener) {
        return listener.player!=null && listener.player.containerMenu instanceof ForgeMenus.PluginMenu;
    }
    private boolean activeSession(ServerGamePacketListenerImpl listener) {
        if (listener==null || !host.primary()) return false;
        var player=listener.player;
        return player!=null && player.connection==listener && sessions.get(player.getUUID())==listener;
    }
    public static boolean denyNativeOpen(ServerPlayer player,net.minecraft.world.inventory.AbstractContainerMenu menu) {
        var hooks=current;
        if (hooks==null || player instanceof FakePlayer || !hooks.host.primary() ||
                !hooks.admittedPlayer(player) || hooks.runtime.locked(player.getUUID())) return false;
        return hooks.storage.denyOpen(player,menu);
    }
    public static boolean menuClick(ServerGamePacketListenerImpl listener,ServerboundContainerClickPacket packet) {
        var hooks=current;
        if (pluginMenu(listener)) return hooks==null || !hooks.activeSession(listener) ||
                MenuTransactions.menuClick(hooks.host,listener,packet);
        return hooks!=null && hooks.activeSession(listener) && !(listener.player instanceof FakePlayer) &&
                hooks.storage.denyClick(listener,packet);
    }
    public static void afterNativeClick(ServerGamePacketListenerImpl listener,ServerboundContainerClickPacket packet) {
        var hooks=current;
        if (hooks!=null && packet.getButtonNum()==40 && hooks.activeSession(listener) &&
                !(listener.player instanceof FakePlayer)) hooks.storage.afterClick(listener,packet);
    }
    public static boolean rejectMenuClose(ServerGamePacketListenerImpl listener,ServerboundContainerClosePacket packet) {
        var hooks=current;
        if (pluginMenu(listener)) return hooks==null || !hooks.activeSession(listener) ||
                MenuTransactions.rejectMenuClose(hooks.host,listener,packet);
        if (hooks==null || !hooks.activeSession(listener) || listener.player instanceof FakePlayer) return false;
        // A close for a superseded window must not close its native replacement.
        var menu=listener.player.containerMenu;
        return packet.getContainerId()!=menu.containerId &&
                NativeStorage.resolve(hooks.host,listener.player,menu)!=null;
    }
    public static boolean rejectCreativeSlot(ServerGamePacketListenerImpl listener) {
        var hooks=current;
        return pluginMenu(listener) && (hooks==null || !hooks.activeSession(listener) ||
                MenuTransactions.rejectCreativeSlot(hooks.host,listener));
    }
    public static net.minecraft.network.protocol.Packet<?> inventory(ServerGamePacketListenerImpl listener,
            net.minecraft.network.protocol.Packet<?> packet) {
        var hooks=current;
        if (hooks!=null && packet instanceof net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket p &&
                hooks.host.primary()) hooks.hands.announced(listener,p.getSlot());
        if (hooks!=null && packet instanceof net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket &&
                hooks.host.primary()) hooks.moves.replace(listener,false);
        if (hooks==null || !hooks.protect) return packet;
        var empty=net.minecraft.world.item.ItemStack.EMPTY;
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket p && restricted(listener))
            return new net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket(p.getContainerId(),p.getStateId(),
                    net.minecraft.core.NonNullList.withSize(p.getItems().size(),empty),empty);
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket p && restricted(listener))
            return new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(p.getContainerId(),p.getStateId(),p.getSlot(),empty);
        return packet;
    }
    public static boolean move(ServerGamePacketListenerImpl listener,ServerboundMovePlayerPacket packet) {
        var hooks=current;
        if (hooks==null || !hooks.host.primary()) return false;
        return hooks.handle(listener,listener.player,packet);
    }
    private boolean handle(ServerGamePacketListenerImpl listener,ServerPlayer p,ServerboundMovePlayerPacket packet) {
        if (p==null || p.getServer()!=host.server || (!protect && moves.isEmpty() && !runtime.movementListener())) return false;
        double x=packet.getX(p.getX()),y=packet.getY(p.getY()),z=packet.getZ(p.getZ());
        float yaw=packet.getYRot(p.getYRot()),pitch=packet.getXRot(p.getXRot());
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) ||
                !Float.isFinite(yaw) || !Float.isFinite(pitch)) return false; // vanilla disconnect
        if (moves.containsKey(listener)) return true;
        UUID id=p.getUUID();
        if (protect && sessions.get(id)!=listener) return true;
        boolean locked=protect && runtime.locked(id);
        if (locked) {
            if (x!=p.getX() || y!=p.getY() || z!=p.getZ()) {
                int tick=host.tick();
                if (!Objects.equals(corrections.put(id,tick),tick))
                    listener.teleport(p.getX(),p.getY(),p.getZ(),p.getYRot(),p.getXRot());
            }
            return true;
        }
        if (p instanceof FakePlayer || !runtime.movementListener() || p.isPassenger() || !p.isAlive()) return false;
        if (p.connection!=listener || !admittedPlayer(p)) return true;
        if (x==p.getX() && y==p.getY() && z==p.getZ() && yaw==p.getYRot() && pitch==p.getXRot()) return false;
        var level=p.serverLevel();
        var key=ForgeHost.key(level);
        var from=new Bridge.Position(key,p.getX(),p.getY(),p.getZ(),p.getYRot(),p.getXRot());
        var to=new Bridge.Position(key,x,y,z,yaw,pitch);
        // The send hook invalidates this packet even if the listener teleports back to the same pose.
        moves.put(listener,true);
        try {
            var result=runtime.moving(id,from,to,()->Boolean.TRUE.equals(moves.get(listener)));
            if (current!=this || !Boolean.TRUE.equals(moves.get(listener)) || p.connection!=listener ||
                    !admittedPlayer(p) || !p.isAlive() || p.isPassenger() || p.serverLevel()!=level ||
                    p.getX()!=from.x() || p.getY()!=from.y() || p.getZ()!=from.z() ||
                    p.getYRot()!=from.yaw() || p.getXRot()!=from.pitch()) return true;
            if (result==null) return false;
            host.teleport(id,result);
            return true;
        } finally { moves.remove(listener); }
    }
}

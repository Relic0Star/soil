package dev.soil.forge;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.HandSwap;
import dev.soil.contract.Bridge.StackData;
import dev.soil.forge.mixin.FrameLock;
import dev.soil.forge.mixin.StandSlots;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.GlowItemFrame;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.event.entity.living.LivingSwapItemsEvent.Hands;

/** Hand actions remain vanilla transactions. Plugins see detached inputs and
 * can veto a pending write, never undo a write already made by another mod. */
final class ForgeHands {
    private final ForgeHost host;
    private final Bridge bridge;
    private Source stopping;
    ForgeHands(ForgeHost host,Bridge bridge) {
        this.host=host;
        this.bridge=bridge;
    }

    private final class Source {
        final ServerPlayer player;
        final ServerGamePacketListenerImpl listener;
        final Level level;
        final Vec3 origin;
        final GameType mode;
        final Inventory inventory;
        final AbstractContainerMenu menu;
        final int slot;
        final ItemStack main,off;
        int announced=-1;
        Source(ServerPlayer player) {
            this.player=player;
            listener=player.connection;
            level=player.level();
            origin=player.position();
            mode=player.gameMode.getGameModeForPlayer();
            menu=player.containerMenu;
            inventory=player.getInventory();
            slot=inventory.selected;
            main=player.getMainHandItem();
            off=player.getOffhandItem();
        }
        boolean connected() {
            return listener!=null && listener.player==player && player.connection==listener &&
                    listener.isAcceptingMessages() && host.find(player.getUUID())==player &&
                    !bridge.locked(player.getUUID());
        }
        boolean sameSelection() {
            return connected() && player.isAlive() && player.level()==level &&
                    player.position().equals(origin) && player.gameMode.getGameModeForPlayer()==mode &&
                    player.containerMenu==menu && player.getInventory()==inventory && inventory.selected==slot;
        }
        boolean current(boolean swap) {
            return sameSelection() && !player.isSpectator() &&
                    player.getMainHandItem()==main && (!swap || player.getOffhandItem()==off);
        }
        void correct(boolean swap) {
            // -2 addresses the actual inventory even if a chest window is open.
            if (!connected() || inventory!=player.getInventory()) return;
            listener.send(new ClientboundContainerSetSlotPacket(-2,0,slot,inventory.getItem(slot)));
            if (swap) listener.send(new ClientboundContainerSetSlotPacket(-2,0,Inventory.SLOT_OFFHAND,
                    player.getOffhandItem()));
        }
    }

    static boolean supportedTarget(Entity target) {
        return target.getClass()==ItemFrame.class && target.getType()==EntityType.ITEM_FRAME ||
                target.getClass()==GlowItemFrame.class && target.getType()==EntityType.GLOW_ITEM_FRAME ||
                target.getClass()==ArmorStand.class && target.getType()==EntityType.ARMOR_STAND;
    }
    private static int rotation(Entity target) {
        return target instanceof ItemFrame frame ? Math.floorMod(frame.getRotation(),8) : 0;
    }
    private static List<ItemStack> equipment(Entity target) {
        if (target instanceof ItemFrame frame) return List.of(frame.getItem());
        var items=new ArrayList<ItemStack>(6);
        for (var slot:EquipmentSlot.values()) items.add(((ArmorStand)target).getItemBySlot(slot));
        return items;
    }
    // Copying an ItemStack can attach different capabilities at its current count.
    private record NativeItem(ItemStack stack,int count,CompoundTag data) {
        static NativeItem read(ItemStack stack) {
            if (stack.isEmpty()) return new NativeItem(stack,0,null);
            boolean plain=stack.areCapsCompatible((net.minecraftforge.common.capabilities.CapabilityDispatcher)null);
            if (plain) return new NativeItem(stack,stack.getCount(),stack.getTag()==null ? null : stack.getTag().copy());
            // save copies the vanilla tag, but may retain a capability writer's object.
            var tag=stack.save(new CompoundTag());
            var caps=tag.get("ForgeCaps");
            if (caps!=null) tag.put("ForgeCaps",caps.copy());
            return new NativeItem(stack,stack.getCount(),tag);
        }
    }
    private record TargetState(List<NativeItem> items,NativeItem main,NativeItem off,boolean instabuild,
                               boolean fixed,boolean small,boolean marker,boolean arms,int disabled) {
        static TargetState read(Source source,Entity target) {
            // Capture the selected copy/split mode before any mod can serialize a capability.
            boolean instabuild=source.player.getAbilities().instabuild;
            var items=equipment(target).stream().map(NativeItem::read).toList();
            var main=NativeItem.read(source.main);
            var off=NativeItem.read(source.off);
            if (target instanceof ArmorStand stand)
                return new TargetState(items,main,off,instabuild,false,stand.isSmall(),stand.isMarker(),stand.isShowArms(),
                        ((StandSlots)stand).soil$disabledSlots());
            return new TargetState(items,main,off,instabuild,((FrameLock)target).soil$fixed(),false,false,false,0);
        }
    }
    private static boolean validTarget(Source source,Entity target,Bridge.EntityUse input,TargetState before) {
        if (!(source.level instanceof ServerLevel level) || target.level()!=level || !target.isAlive() ||
                !level.getWorldBorder().isWithinBounds(target.blockPosition()) ||
                !source.player.canReachRaw(target,3.0)) return false;
        return before.equals(TargetState.read(source,target)) &&
                source.current(true) && PacketHooks.currentPlayer(source.player) &&
                level.getEntity(target.getId())==target && level.getEntity(target.getUUID())==target &&
                input.rotation()==rotation(target) && input.facing().equals(target.getDirection().name()) &&
                input.target().equals(ForgeHost.snapshot(target)) &&
                source.player.getAbilities().instabuild==before.instabuild();
    }
    boolean denyEntityUse(ServerPlayer player,Entity target,InteractionHand hand,Vec3 hit,EquipmentSlot slot) {
        return denyEntityUse(player,target,hand,hit,slot,null);
    }
    boolean denyFrameChange(ServerPlayer player,ItemFrame target,InteractionHand hand,boolean place) {
        return denyEntityUse(player,target,hand,null,null,place);
    }
    private boolean denyEntityUse(ServerPlayer player,Entity target,InteractionHand hand,Vec3 hit,EquipmentSlot slot,
                                  Boolean place) {
        var source=new Source(player);
        try {
            if (!source.current(true) || target.level()!=source.level || !target.isAlive() ||
                    hit!=null && (!Double.isFinite(hit.x) || !Double.isFinite(hit.y) || !Double.isFinite(hit.z)))
                return true;
            var before=TargetState.read(source,target);
            var input=new Bridge.EntityUse(player.getUUID(),ForgeHost.snapshot(target),hand==InteractionHand.OFF_HAND,
                    hit==null ? null : new Bridge.Hit(hit.x,hit.y,hit.z),
                    before.items().stream().map(i->host.stackData(i.stack())).toList(),rotation(target),target.getDirection().name());
            var held=slot!=null || Boolean.TRUE.equals(place) ? host.stackData(player.getItemInHand(hand)) : null;
            if (validTarget(source,target,input,before)) {
                boolean allow;
                if (place!=null) allow=!before.fixed() && bridge.changeFrame(input,place ? held : input.items().get(0),place);
                else if (slot!=null) allow=bridge.manipulateStand(input,slot.ordinal(),held);
                else allow=bridge.entityUse(input);
                if (allow && validTarget(source,target,input,before)) return false;
            }
        } catch (RuntimeException | LinkageError failure) {
            org.slf4j.LoggerFactory.getLogger("SoilPlugins").warn("Native entity use failed",failure);
        }
        if (PacketHooks.currentPlayer(player)) source.correct(true);
        return true;
    }

    // Only ordinary source blocks and unobstructed destinations. No speculative
    // pickup, block placement, ray trace or second Forge event is performed.
    boolean denyBucket(ServerPlayer player,ServerLevel level,InteractionHand hand,ItemStack original,
                       BlockHitResult hit,BlockPos affected,boolean fill) {
        if (original.getItem().getClass()!=BucketItem.class || player.level()!=level ||
                player.getItemInHand(hand)!=original || !player.isAlive() || player.isSpectator()) return false;
        var clicked=hit.getBlockPos();
        var face=hit.getDirection();
        var block=SoilPlugins.loadedBlock(level,clicked);
        var target=clicked.equals(affected) ? block : SoilPlugins.loadedBlock(level,affected);
        if (block==null || target==null || !host.vanillaBlock(block.getBlock()) ||
                !host.vanillaBlock(target.getBlock())) return false;
        ItemStack result;
        if (fill) {
            if (!original.is(Items.BUCKET) || !clicked.equals(affected) ||
                    !block.is(Blocks.WATER) && !block.is(Blocks.LAVA) || block.getValue(LiquidBlock.LEVEL)!=0) return false;
            result=new ItemStack(block.is(Blocks.WATER) ? Items.WATER_BUCKET : Items.LAVA_BUCKET);
        } else {
            if (!original.is(Items.WATER_BUCKET) && !original.is(Items.LAVA_BUCKET) ||
                    !affected.equals(clicked.relative(face)) || !target.isAir() ||
                    original.is(Items.WATER_BUCKET) && level.dimensionType().ultraWarm()) return false;
            result=new ItemStack(Items.BUCKET);
        }
        var source=new Source(player);
        try {
            var held=host.stackData(original);
            var offered=host.stackData(result);
            if (held.nativeOnly() || offered.nativeOnly() || held.amount()>original.getMaxStackSize()) return false;
            var input=new Bridge.BucketUse(player.getUUID(),ForgeHost.at(level,affected),ForgeHost.at(level,clicked),
                    face.name(),hand==InteractionHand.OFF_HAND,held,offered,fill);
            if (source.current(true) && bridge.bucket(input) && source.current(true) &&
                    PacketHooks.currentPlayer(player) && held.equals(host.stackData(original)) &&
                    SoilPlugins.loadedBlock(level,clicked)==block && SoilPlugins.loadedBlock(level,affected)==target &&
                    level.mayInteract(player,clicked) && player.mayUseItemAt(clicked.relative(face),face,original))
                return false;
        } catch (RuntimeException | LinkageError failure) {
            org.slf4j.LoggerFactory.getLogger("SoilPlugins").warn("Native bucket use failed",failure);
        }
        if (source.connected() && PacketHooks.currentPlayer(player)) {
            if (player.level()==level) {
                correctBlock(source.listener,level,affected);
                if (!clicked.equals(affected)) correctBlock(source.listener,level,clicked);
            }
            if (player.containerMenu==player.inventoryMenu) player.inventoryMenu.sendAllDataToRemote();
            else source.correct(true);
        }
        return true;
    }
    private static void correctBlock(ServerGamePacketListenerImpl listener,ServerLevel level,BlockPos pos) {
        var state=SoilPlugins.loadedBlock(level,pos);
        if (state!=null) listener.send(new ClientboundBlockUpdatePacket(pos,state));
    }

    boolean denyHeld(ServerPlayer player,int next) {
        var source=new Source(player);
        try {
            if (source.sameSelection() && !host.selectionDenied(bridge,player,source.slot,next) &&
                    source.sameSelection()) return false;
        } catch (RuntimeException | LinkageError failure) {
            org.slf4j.LoggerFactory.getLogger("SoilPlugins").warn("Hotbar selection rejected",failure);
        }
        // The listener may have deliberately selected a third slot. Neither
        // the old packet nor its correction may overwrite that choice.
        if (source.connected()) ForgeHost.syncSelection(player);
        return true;
    }

    // Forge calls Item.onStopUsing between the plugin decision and the
    // vanilla slot write. A mod can change the selection with or without
    // telling the client. Observe only that synchronous callback.
    boolean stopForSelection(ServerPlayer player) {
        var source=new Source(player);
        var outer=stopping;
        stopping=source;
        try { player.stopUsingItem(); }
        finally { stopping=outer; }
        if (source.sameSelection() && source.announced<0) return false;
        if (source.connected() && source.announced!=player.getInventory().selected)
            ForgeHost.syncSelection(player);
        return true;
    }
    void announced(ServerGamePacketListenerImpl listener,int slot) {
        if (stopping!=null && stopping.listener==listener) stopping.announced=slot;
    }

    boolean denyDrop(ServerPlayer player,boolean all) {
        var source=new Source(player);
        if (!source.current(false)) return true;
        var stack=source.main;
        if (stack.isEmpty()) return false;
        var original=host.stackData(stack);
        if (original.nativeOnly() || original.amount()>stack.getMaxStackSize()) return false;
        var offered=all || original.amount()==1 ? original : new StackData(original.key(),1,original.tag());
        if (offered!=original) {
            // A Forge capability can be attached only to a single-item stack.
            try { host.stack(offered); }
            catch (IllegalArgumentException | UnsupportedOperationException unsupported) { return false; }
        }
        try {
            if (source.current(false) && original.equals(host.stackData(stack)) &&
                    !bridge.denyDrop(player.getUUID(),offered) && source.current(false) &&
                    original.equals(host.stackData(stack))) return false;
        } catch (RuntimeException | LinkageError failure) {
            org.slf4j.LoggerFactory.getLogger("SoilPlugins").warn("Hotbar drop rejected",failure);
        }
        source.correct(false);
        return true;
    }

    static Hands cancelled(ServerPlayer player) {
        // Forge's posted event may already be at MONITOR. Never cancel it
        // again or post another event. Only the vanilla caller sees this result.
        var cancelled=new Hands(player);
        cancelled.setCanceled(true);
        return cancelled;
    }

    Hands swap(ServerPlayer player) {
        var source=new Source(player);
        if (!source.current(true)) return cancelled(player);
        var nativeEvent=ForgeHooks.onLivingSwapHandItems(player);
        if (nativeEvent.isCanceled()) {
            source.correct(true);
            return nativeEvent;
        }
        try {
            if (source.current(true)) {
                var result=decide(source,nativeEvent);
                if (result!=null) return result;
            }
        } catch (RuntimeException | LinkageError failure) {
            org.slf4j.LoggerFactory.getLogger("SoilPlugins").warn("Hand swap rejected",failure);
        }
        source.correct(true);
        return cancelled(player);
    }

    private Hands decide(Source source,Hands event) {
        var main=event.getItemSwappedToMainHand();
        var off=event.getItemSwappedToOffHand();
        // A read-only listener must not reject a legal native transfer of a
        // pre-existing oversized stack. Never allow plugins to create one.
        if (oversized(source.main) || oversized(source.off) || oversized(main) || oversized(off)) return event;
        var beforeMain=host.stackData(source.main);
        var beforeOff=host.stackData(source.off);
        var original=new HandSwap(host.stackData(main),host.stackData(off));
        if (beforeMain.nativeOnly() || beforeOff.nativeOnly() || original.main().nativeOnly() ||
                original.off().nativeOnly()) return event;
        var result=bridge.swapHands(source.player.getUUID(),original);
        if (result==null || !source.current(true)) return null;
        // Construct both changed destinations before letting vanilla touch
        // either hand. Preserve Forge's exact object for an unchanged result.
        var toMain=original.main().equals(result.main()) ? main : host.stack(result.main());
        var toOff=original.off().equals(result.off()) ? off : host.stack(result.off());
        if (!source.current(true) || !beforeMain.equals(host.stackData(source.main)) ||
                !beforeOff.equals(host.stackData(source.off)) || !original.main().equals(host.stackData(main)) ||
                !original.off().equals(host.stackData(off)) || event.getItemSwappedToMainHand()!=main ||
                event.getItemSwappedToOffHand()!=off) return null;
        if (toMain==main && toOff==off) return event;
        var edited=new Hands(source.player);
        edited.setItemSwappedToMainHand(toMain);
        edited.setItemSwappedToOffHand(toOff);
        return edited;
    }
    private static boolean oversized(ItemStack stack) {
        return !stack.isEmpty() && stack.getCount()>stack.getMaxStackSize();
    }
}

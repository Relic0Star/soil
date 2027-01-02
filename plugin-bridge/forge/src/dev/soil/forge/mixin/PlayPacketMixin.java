package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import java.util.concurrent.CompletableFuture;
import net.minecraft.network.chat.*;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Forge 47.4.32 SRG names. Game packets only. Login, chat signatures, keepalives
 * and teleport confirmations continue through the native protocol. */
@Mixin(value=ServerGamePacketListenerImpl.class,remap=false)
abstract class PlayPacketMixin {
    @Unique private CompletableFuture<?> soil$decoration;
    @Unique private PlayerChatMessage soil$message;
    @Unique private boolean soil$watchSelection;
    @Unique private ServerboundSetCarriedItemPacket soil$staleSelection;
    @Shadow private void m_243086_(PlayerChatMessage message) { throw new AssertionError(); }

    // Vanilla reaches this call only for a valid, changed slot, after its
    // packet-thread check and before it stops using an item in the main hand.
    @Inject(method="m_7798_(Lnet/minecraft/network/protocol/game/ServerboundSetCarriedItemPacket;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/server/level/ServerPlayer;"+
                    "m_7655_()Lnet/minecraft/world/InteractionHand;"),cancellable=true,require=1,allow=1)
    private void soil$held(ServerboundSetCarriedItemPacket packet,CallbackInfo ci) {
        var action=PacketHooks.select((ServerGamePacketListenerImpl)(Object)this,packet.getSlot());
        // Remember the decision for this packet even if the final listener
        // unregistered itself. No plugin runs between this and stopUsingItem.
        soil$watchSelection=action==PacketHooks.Selection.WATCH;
        if (action==PacketHooks.Selection.CANCEL) ci.cancel();
    }

    @Redirect(method="m_7798_(Lnet/minecraft/network/protocol/game/ServerboundSetCarriedItemPacket;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/server/level/ServerPlayer;m_5810_()V"),require=1,allow=1)
    private void soil$stopForSelection(ServerPlayer player,ServerboundSetCarriedItemPacket packet) {
        soil$staleSelection=PacketHooks.stopForSelection(player,soil$watchSelection) ? packet : null;
    }
    // The second inventory lookup is the write, after the native stop callback.
    @Inject(method="m_7798_(Lnet/minecraft/network/protocol/game/ServerboundSetCarriedItemPacket;)V",
            at=@At(value="INVOKE",ordinal=1,target="Lnet/minecraft/server/level/ServerPlayer;"+
                    "m_150109_()Lnet/minecraft/world/entity/player/Inventory;"),cancellable=true,require=1,allow=1)
    private void soil$commitSelection(ServerboundSetCarriedItemPacket packet,CallbackInfo ci) {
        if (soil$staleSelection==packet) ci.cancel();
        soil$staleSelection=null;
    }

    @Redirect(method="m_7502_(Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket;)V",
            at=@At(value="INVOKE",target="Lnet/minecraftforge/common/ForgeHooks;"+
                    "onLivingSwapHandItems(Lnet/minecraft/world/entity/LivingEntity;)"+
                    "Lnet/minecraftforge/event/entity/living/LivingSwapItemsEvent$Hands;"),require=1,allow=1)
    private net.minecraftforge.event.entity.living.LivingSwapItemsEvent.Hands soil$swapHands(
            net.minecraft.world.entity.LivingEntity actor) {
        return PacketHooks.swapHands((ServerGamePacketListenerImpl)(Object)this,actor);
    }
    @Inject(method="m_7502_(Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/server/level/ServerPlayer;m_5810_()V",
                    shift=At.Shift.AFTER),require=1,allow=1)
    private void soil$swapped(CallbackInfo ci) {
        PacketHooks.afterSwap((ServerGamePacketListenerImpl)(Object)this);
    }

    @Redirect(method="m_244887_",at=@At(value="INVOKE",target=
            "Lnet/minecraft/network/chat/ChatDecorator;m_236961_(Lnet/minecraft/server/level/ServerPlayer;"+
            "Lnet/minecraft/network/chat/Component;)Ljava/util/concurrent/CompletableFuture;"),require=1)
    private CompletableFuture<Component> soil$decorate(ChatDecorator original,ServerPlayer player,Component input) {
        return PacketHooks.decorate(original,player,input);
    }

    // The Forge 47.4.32 callback keeps the literal lambda name and passes
    // the decorator before the original signed message and filter future.
    @Redirect(method="lambda$handleChat$8",at=@At(value="INVOKE",target=
            "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;m_243086_("+
            "Lnet/minecraft/network/chat/PlayerChatMessage;)V"),require=1)
    private void soil$ready(ServerGamePacketListenerImpl listener,PlayerChatMessage message,
                            CompletableFuture<?> decorator,PlayerChatMessage original,
                            CompletableFuture<?> filter,Void ignored) {
        if (listener!=(Object)this) throw new IllegalStateException("Chat listener mismatch");
        var previous=soil$decoration;
        var prior=soil$message;
        soil$decoration=decorator;
        soil$message=message;
        try { m_243086_(message); }
        finally { soil$decoration=previous;soil$message=prior; }
    }

    @Redirect(method="m_243086_",at=@At(value="INVOKE",target=
            "Lnet/minecraft/server/players/PlayerList;m_243049_(Lnet/minecraft/network/chat/PlayerChatMessage;"+
            "Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V"),require=1)
    private void soil$chat(net.minecraft.server.players.PlayerList list,net.minecraft.network.chat.PlayerChatMessage message,
            net.minecraft.server.level.ServerPlayer player,net.minecraft.network.chat.ChatType.Bound type) {
        PacketHooks.broadcast(list,message,player,type,soil$message==message?soil$decoration:null);
    }
    @ModifyVariable(method="m_243119_",at=@At("HEAD"),argsOnly=true,ordinal=0,require=1)
    private net.minecraft.network.protocol.Packet<?> soil$inventory(net.minecraft.network.protocol.Packet<?> packet) {
        return PacketHooks.inventory((ServerGamePacketListenerImpl)(Object)this,packet);
    }
    @Inject(method="m_7185_",at=@At("HEAD"),cancellable=true,require=1)
    private void soil$move(ServerboundMovePlayerPacket packet,CallbackInfo ci) {
        if (PacketHooks.move((ServerGamePacketListenerImpl)(Object)this,packet)) ci.cancel();
    }
    // Keep the HEAD login gate first. Vanilla has checked the window, spectator
    // status, menu validity and slot, but has not yet suppressed remote updates.
    @Inject(method="m_5914_",at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/inventory/AbstractContainerMenu;m_150443_()V"),cancellable=true,require=1)
    private void soil$menuClick(ServerboundContainerClickPacket packet,CallbackInfo ci) {
        if (PacketHooks.menuClick((ServerGamePacketListenerImpl)(Object)this,packet)) ci.cancel();
    }
    @Inject(method="m_5914_",at=@At(value="INVOKE",shift=At.Shift.AFTER,target=
            "Lnet/minecraft/world/inventory/AbstractContainerMenu;m_150399_(IILnet/minecraft/world/inventory/ClickType;"+
            "Lnet/minecraft/world/entity/player/Player;)V"),require=1,allow=1)
    private void soil$afterNativeClick(ServerboundContainerClickPacket packet,CallbackInfo ci) {
        PacketHooks.afterNativeClick((ServerGamePacketListenerImpl)(Object)this,packet);
    }
    @Inject(method="m_7951_",at=@At(value="INVOKE",target=
            "Lnet/minecraft/server/level/ServerPlayer;m_9230_()V"),cancellable=true,require=1)
    private void soil$menuClose(ServerboundContainerClosePacket packet,CallbackInfo ci) {
        if (PacketHooks.rejectMenuClose((ServerGamePacketListenerImpl)(Object)this,packet)) ci.cancel();
    }
    @Redirect(method="m_6946_(Lnet/minecraft/network/protocol/game/ServerboundInteractPacket;)V",
            at=@At(value="INVOKE",target="Lnet/minecraft/network/protocol/game/ServerboundInteractPacket;"+
                    "m_179617_(Lnet/minecraft/network/protocol/game/ServerboundInteractPacket$Handler;)V"),
            require=1,allow=1)
    private void soil$entityPacket(ServerboundInteractPacket packet,ServerboundInteractPacket.Handler handler) {
        PacketHooks.entityPacket((ServerGamePacketListenerImpl)(Object)this,packet,handler);
    }
    @Inject(method="m_5964_",at=@At(value="INVOKE",shift=At.Shift.AFTER,target=
            "Lnet/minecraft/network/protocol/PacketUtils;m_131359_(Lnet/minecraft/network/protocol/Packet;"+
            "Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V"),cancellable=true,require=1)
    private void soil$creativeSlot(CallbackInfo ci) {
        if (PacketHooks.rejectCreativeSlot((ServerGamePacketListenerImpl)(Object)this)) ci.cancel();
    }
    @Inject(method={
            "m_5659_","m_5681_","m_5918_","m_5938_","m_6828_", // vehicles, commands, movement, flight
            "m_5760_","m_6371_","m_6946_","m_7502_", // item use, blocks, entities, digging and dropping
            "m_5914_","m_5964_","m_6557_","m_7191_","m_7798_","m_7965_", // inventory
            "m_5527_","m_5591_","m_5712_","m_6321_","m_6829_", // signs, anvils, beacons, trades, books
            "m_6449_","m_6629_","m_7192_","m_7424_","m_8019_", // command and structure blocks
            "m_6780_","m_7548_","m_6936_","m_7477_","m_7728_","m_7741_" // queries and privileged controls
    },at=@At("HEAD"),cancellable=true,require=31)
    private void soil$beforePlay(CallbackInfo ci) {
        if (PacketHooks.restricted((ServerGamePacketListenerImpl)(Object)this)) ci.cancel();
    }
}

package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Forge 47.4.32 SRG names. Game packets only. Login, chat signatures, keepalives
 * and teleport confirmations continue through the native protocol. */
@Mixin(value=ServerGamePacketListenerImpl.class,remap=false)
abstract class PlayPacketMixin {
    @Redirect(method="m_243086_",at=@At(value="INVOKE",target=
            "Lnet/minecraft/server/players/PlayerList;m_243049_(Lnet/minecraft/network/chat/PlayerChatMessage;"+
            "Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V"),require=1)
    private void soil$chat(net.minecraft.server.players.PlayerList list,net.minecraft.network.chat.PlayerChatMessage message,
            net.minecraft.server.level.ServerPlayer player,net.minecraft.network.chat.ChatType.Bound type) {
        PacketHooks.broadcast(list,message,player,type);
    }
    @ModifyVariable(method="m_243119_",at=@At("HEAD"),argsOnly=true,ordinal=0,require=1)
    private net.minecraft.network.protocol.Packet<?> soil$inventory(net.minecraft.network.protocol.Packet<?> packet) {
        return PacketHooks.inventory((ServerGamePacketListenerImpl)(Object)this,packet);
    }
    @Inject(method="m_7185_",at=@At("HEAD"),cancellable=true,require=1)
    private void soil$move(ServerboundMovePlayerPacket packet,CallbackInfo ci) {
        if (PacketHooks.move((ServerGamePacketListenerImpl)(Object)this,packet)) ci.cancel();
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

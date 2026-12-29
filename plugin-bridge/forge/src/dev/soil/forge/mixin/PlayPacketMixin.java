package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import java.util.concurrent.CompletableFuture;
import net.minecraft.network.chat.*;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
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
    @Shadow private void m_243086_(PlayerChatMessage message) { throw new AssertionError(); }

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

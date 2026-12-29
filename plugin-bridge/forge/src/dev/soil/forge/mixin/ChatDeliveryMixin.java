package dev.soil.forge.mixin;

import dev.soil.forge.ChatDelivery;
import java.util.function.Predicate;
import net.minecraft.network.chat.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=PlayerList.class,remap=false)
abstract class ChatDeliveryMixin implements ChatDelivery.Boundary {
    @Redirect(method="m_245148_",at=@At(value="INVOKE",target=
            "Lnet/minecraft/server/MinecraftServer;m_241158_(Lnet/minecraft/network/chat/Component;"+
            "Lnet/minecraft/network/chat/ChatType$Bound;Ljava/lang/String;)V"),require=1)
    private void soil$log(MinecraftServer server,Component content,ChatType.Bound type,String trust,
                          PlayerChatMessage original,Predicate<ServerPlayer> filter,
                          ServerPlayer source,ChatType.Bound bound) {
        ChatDelivery.log(server,content,type,trust,original);
    }

    @Redirect(method="m_245148_",at=@At(value="INVOKE",target=
            "Lnet/minecraft/server/level/ServerPlayer;m_245069_(Lnet/minecraft/network/chat/OutgoingChatMessage;"+
            "ZLnet/minecraft/network/chat/ChatType$Bound;)V"),require=1)
    private void soil$deliver(ServerPlayer target,OutgoingChatMessage outgoing,boolean filtered,ChatType.Bound type,
                              PlayerChatMessage original,Predicate<ServerPlayer> filter,
                              ServerPlayer source,ChatType.Bound bound) {
        ChatDelivery.deliver(target,outgoing,filtered,type,original);
    }
}

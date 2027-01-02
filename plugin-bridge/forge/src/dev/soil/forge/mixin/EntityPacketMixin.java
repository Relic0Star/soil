package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets="net.minecraft.server.network.ServerGamePacketListenerImpl$1",remap=false)
abstract class EntityPacketMixin {
    @Shadow @Final private Entity val$entity;

    // This point is after the item feature check and the capability callbacks in ItemStack.copy.
    @Inject(method="m_143678_",at=@At(value="INVOKE",target=
            "Lnet/minecraft/server/network/ServerGamePacketListenerImpl$EntityInteraction;m_143694_("+
            "Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/entity/Entity;"+
            "Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;"),cancellable=true,require=1,allow=1)
    private void soil$arm(CallbackInfo ci) {
        if (!PacketHooks.armEntity((ServerboundInteractPacket.Handler)(Object)this,val$entity)) ci.cancel();
    }

    @Redirect(method="lambda$onInteraction$0",at=@At(value="INVOKE",target=
            "Lnet/minecraftforge/common/ForgeHooks;onInteractEntityAt(Lnet/minecraft/world/entity/player/Player;"+
            "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/InteractionHand;)"+
            "Lnet/minecraft/world/InteractionResult;"),require=1,allow=1)
    private InteractionResult soil$precise(Player player,Entity target,Vec3 hit,InteractionHand hand) {
        return PacketHooks.useEntity(player,target,hand,hit);
    }
}

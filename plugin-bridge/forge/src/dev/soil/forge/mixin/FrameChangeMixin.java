package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value=ItemFrame.class,remap=false)
abstract class FrameChangeMixin {
    @Unique private static final String INTERACT="m_6096_(Lnet/minecraft/world/entity/player/Player;"+
            "Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;";

    @Inject(method=INTERACT,at=@At("HEAD"),cancellable=true,require=1,allow=1)
    private void soil$enter(Player player,InteractionHand hand,CallbackInfoReturnable<InteractionResult> ci) {
        if (!PacketHooks.enterFrame((ItemFrame)(Object)this,player,hand)) ci.setReturnValue(InteractionResult.FAIL);
    }

    // Fixed frames, empty hands over empty frames and maps at their marker limit have returned.
    @Inject(method=INTERACT,at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/entity/decoration/ItemFrame;m_31805_(Lnet/minecraft/world/item/ItemStack;)V"),
            cancellable=true,require=1,allow=1)
    private void soil$place(Player player,InteractionHand hand,CallbackInfoReturnable<InteractionResult> ci) {
        if (PacketHooks.denyFrameWrite((ItemFrame)(Object)this,player,hand,true)) ci.setReturnValue(InteractionResult.FAIL);
    }

    // A cancelled rotation must also suppress its sound.
    @Inject(method=INTERACT,at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/entity/decoration/ItemFrame;m_142545_()Lnet/minecraft/sounds/SoundEvent;"),
            cancellable=true,require=1,allow=1)
    private void soil$rotate(Player player,InteractionHand hand,CallbackInfoReturnable<InteractionResult> ci) {
        if (PacketHooks.denyFrameWrite((ItemFrame)(Object)this,player,hand,false)) ci.setReturnValue(InteractionResult.FAIL);
    }
}

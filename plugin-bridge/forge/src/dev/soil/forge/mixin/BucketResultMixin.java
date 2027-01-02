package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

/** Even a FAIL result can write the hand or restore a creative stack's old count.
 * Stop only the invocation carrying the bridge's bucket rejection. */
@Mixin(value=ServerPlayerGameMode.class,remap=false)
abstract class BucketResultMixin {
    @Inject(method="m_6261_(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;"+
            "Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
            at=@At(value="INVOKE",target="Lnet/minecraft/world/InteractionResultHolder;m_19095_()Ljava/lang/Object;"),
            locals=LocalCapture.CAPTURE_FAILHARD,cancellable=true,require=1,allow=1)
    private void soil$bucketResult(ServerPlayer player,Level level,ItemStack original,InteractionHand hand,
            CallbackInfoReturnable<InteractionResult> cir,InteractionResult cancelResult,int count,int damage,
            InteractionResultHolder<ItemStack> result) {
        if (PacketHooks.rejectedBucket(result)) cir.setReturnValue(InteractionResult.FAIL);
    }
}

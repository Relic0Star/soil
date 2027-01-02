package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

/** Forge 47.4.32 has already handled onBucketUse and both permission checks. */
@Mixin(value=BucketItem.class,remap=false)
abstract class NativeBucketMixin {
    @Unique private static final String USE="m_7203_(Lnet/minecraft/world/level/Level;"+
            "Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)"+
            "Lnet/minecraft/world/InteractionResultHolder;";

    @Inject(method=USE,at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/level/block/BucketPickup;m_142598_(Lnet/minecraft/world/level/LevelAccessor;"+
            "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/item/ItemStack;"),
            locals=LocalCapture.CAPTURE_FAILHARD,cancellable=true,require=1,allow=1)
    private void soil$fillBucket(Level level,Player player,InteractionHand hand,
            CallbackInfoReturnable<InteractionResultHolder<ItemStack>> cir,ItemStack original,
            BlockHitResult hit,InteractionResultHolder<ItemStack> forgeResult,BlockPos clicked) {
        if ((Object)this==original.getItem() && PacketHooks.denyBucket(level,player,hand,original,hit,clicked,true))
            cir.setReturnValue(PacketHooks.rejectedBucket(player,hand));
    }

    // Use the destination chosen by BucketItem before emptyContents can retry internally.
    @Inject(method=USE,at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/item/BucketItem;emptyContents(Lnet/minecraft/world/entity/player/Player;"+
            "Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/BlockHitResult;"+
            "Lnet/minecraft/world/item/ItemStack;)Z"),
            locals=LocalCapture.CAPTURE_FAILHARD,cancellable=true,require=1,allow=1)
    private void soil$emptyBucket(Level level,Player player,InteractionHand hand,
            CallbackInfoReturnable<InteractionResultHolder<ItemStack>> cir,ItemStack original,
            BlockHitResult hit,InteractionResultHolder<ItemStack> forgeResult,BlockPos clicked,
            Direction face,BlockPos adjacent,BlockState state,BlockPos affected) {
        if ((Object)this==original.getItem() && PacketHooks.denyBucket(level,player,hand,original,hit,affected,false))
            cir.setReturnValue(PacketHooks.rejectedBucket(player,hand));
    }
}

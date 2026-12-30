package dev.soil.dropcompat.mixin;

import dev.soil.dropcompat.DropCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ItemEntity.class, remap = false, priority = 1200)
abstract class FrictionOverrideMixin {
    // Count the entire tick independently of either movement callback.
    @Inject(method = "m_8119_()V", at = @At("HEAD"), require = 1, allow = 1)
    private void dropcompat$observeTick(CallbackInfo ci) {
        DropCompat.observed(false);
    }

    // Claim exactly the Forge call Soil also targets. Preserve its return value.
    @Redirect(method = "m_8119_()V", require = 1, allow = 1, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;getFriction(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)F"))
    private float dropcompat$forwardFriction(BlockState state, LevelReader world, BlockPos pos, Entity item) {
        DropCompat.observed(true);
        return state.getFriction(world, pos, item);
    }
}

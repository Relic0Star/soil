package dev.regionforgeprobe.mixin;

import dev.regionforgeprobe.InventoryProbe;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe the actual vanilla ticker before it decrements the cooldown. */
@Mixin(value = HopperBlockEntity.class, remap = false, priority = 800)
abstract class HopperOwnerProbeMixin {
    @Shadow private int f_59302_; // cooldownTime

    @Inject(method = "m_155573_", at = @At("HEAD"), require = 1, allow = 1)
    private static void regionforgeprobe$cooldown(Level level, BlockPos pos, BlockState state,
                                                  HopperBlockEntity hopper, CallbackInfo ci) {
        if (((HopperOwnerProbeMixin) (Object) hopper).f_59302_ > 1)
            InventoryProbe.hopperTick(level, hopper);
    }
}

package dev.regionforge.mixin;

import dev.regionforge.runtime.RandomTicks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = ServerLevel.class, remap = false)
abstract class RandomSelectionMixin {
    @Redirect(method = "m_8714_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;m_222972_(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
    private void regionforge$selectPlant(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        var batch = RandomTicks.current(level);
        if (batch == null || !batch.select(state, pos)) state.randomTick(level, pos, random);
    }

    @Redirect(method = "m_8714_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/material/FluidState;m_230562_(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
    private void regionforge$beforeFluid(FluidState state, Level level, BlockPos pos, RandomSource random) {
        var batch = RandomTicks.current((ServerLevel) level);
        if (batch != null) batch.flush();
        state.randomTick(level, pos, random);
    }
}

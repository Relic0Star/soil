package dev.regionforge.mixin;

import dev.regionforge.runtime.RandomTicks;
import dev.regionforge.runtime.OperationHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = ServerLevel.class, remap = false)
abstract class RandomSelectionMixin {
    // Leave the weather RNG, active sections and all block reads untouched.
    @Redirect(method="m_8714_",require=0,at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/chunk/LevelChunkSection;m_63014_()Z"))
    private boolean regionforge$sampleSection(LevelChunkSection section,LevelChunk chunk,int speed) {
        if (!section.isRandomlyTicking()) return false;
        var batch=RandomTicks.current((ServerLevel)(Object)this);
        return batch==null || !batch.indexed() || section.getClass()!=LevelChunkSection.class || !batch.skip(section,speed);
    }

    @Redirect(method = "m_8714_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;m_222972_(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
    private void regionforge$selectPlant(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        var batch = RandomTicks.current(level);
        if (batch == null || !batch.select(state, pos)) {
            OperationHooks.random(level, state);
            state.randomTick(level, pos, random);
        }
    }

    @Redirect(method = "m_8714_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/material/FluidState;m_230562_(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
    private void regionforge$beforeFluid(FluidState state, Level level, BlockPos pos, RandomSource random) {
        var batch = RandomTicks.current((ServerLevel) level);
        if (batch != null) batch.beforeFluid();
        OperationHooks.random(level, state);
        state.randomTick(level, pos, random);
    }
}

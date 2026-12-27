package dev.regionforge.mixin;

import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = {DiodeBlock.class, RedstoneLampBlock.class, ObserverBlock.class}, remap = false)
abstract class CircuitTickMixin {
    @Inject(method = "m_213897_", at = @At("HEAD"))
    private void regionforge$actualCircuitTick(BlockState state, ServerLevel world, BlockPos pos,
                                               RandomSource random, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope != null) {
            scope.check(world);
            scope.recordCircuit();
        }
    }
}

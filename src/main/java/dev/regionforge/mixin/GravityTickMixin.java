package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.ActorTicks;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = FallingBlock.class, remap = false, priority = 900)
abstract class GravityTickMixin {
    @Inject(method = "m_213897_", at = @At("HEAD"))
    private void regionforge$actualGravityTick(BlockState state, ServerLevel world, BlockPos pos,
                                              RandomSource random, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope != null) {
            scope.check(world);
            scope.recordBlock();
        }
    }

    @Redirect(method = "m_213897_", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/FallingBlock;m_53241_(Lnet/minecraft/world/level/block/state/BlockState;)Z"))
    private boolean regionforge$startSupport(BlockState state) {
        return ActorTicks.freeBelow(state);
    }

    @Redirect(method = "m_213897_", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/item/FallingBlockEntity;m_201971_(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/entity/item/FallingBlockEntity;"))
    private FallingBlockEntity regionforge$fall(Level level, BlockPos pos, BlockState state) {
        var scope = LivePhase.scope();
        if (scope == null) return FallingBlockEntity.fall(level, pos, state);
        scope.check(level);
        return scope.call(FALLING_SPAWN, () -> FallingBlockEntity.fall(level, pos, state));
    }
}

package dev.regionforge.mixin;

import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = BlockEntity.class, remap = false)
abstract class ContainerChangeMixin {
    @Shadow protected static void m_155232_(Level level, BlockPos pos, BlockState state) { throw new AssertionError(); }

    @Inject(method = "m_155232_", at = @At("HEAD"), cancellable = true)
    private static void regionforge$dirty(Level level, BlockPos pos, BlockState state, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        scope.check(level);
        scope.containerChanged(pos, () -> m_155232_(level, pos, state));
        ci.cancel();
    }
}

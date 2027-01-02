package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Level.class, remap = false)
abstract class ActorLevelMixin {
    @Inject(method = "m_7702_", at = @At("HEAD"), cancellable = true)
    private void regionforge$blockEntity(BlockPos pos, CallbackInfoReturnable<BlockEntity> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        Level level = (Level) (Object) this;
        scope.check(level);
        var local = scope.container(pos);
        cir.setReturnValue(local != null ? local : scope.call(BLOCK_ENTITY_READ, () -> level.getBlockEntity(pos)));
    }

    @Inject(method = "m_6933_", at = @At("HEAD"), cancellable = true)
    private void regionforge$setBlock(BlockPos pos, BlockState state, int flags, int depth, CallbackInfoReturnable<Boolean> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        Level level = (Level) (Object) this;
        scope.check(level);
        cir.setReturnValue(scope.call(BLOCK_SET, () -> level.setBlock(pos, state, flags, depth)));
    }

    @Inject(method = "m_7740_", at = @At("HEAD"), cancellable = true)
    private void regionforge$destroy(BlockPos pos, boolean drops, Entity cause, int depth, CallbackInfoReturnable<Boolean> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        Level level = (Level) (Object) this;
        scope.check(level);
        cir.setReturnValue(scope.call(BLOCK_DESTROY, () -> level.destroyBlock(pos, drops, cause, depth)));
    }
}

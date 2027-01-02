package dev.regionforge.mixin;

import dev.regionforge.runtime.LivePhase;
import dev.regionforge.runtime.OperationHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import java.util.function.BooleanSupplier;

@Mixin(value = HopperBlockEntity.class, remap = false)
abstract class HopperTickMixin {
    @Inject(method = "m_155573_", at = @At("HEAD"))
    private static void regionforge$hopper(Level level, BlockPos pos, BlockState state, HopperBlockEntity hopper,
                                          CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope != null) {
            scope.check(level);
            scope.recordHopper();
        }
    }

    @Inject(method = "m_155578_", at = @At("RETURN"))
    private static void regionforge$moved(Level level, BlockPos pos, BlockState state, HopperBlockEntity hopper,
                                          BooleanSupplier pickup, CallbackInfoReturnable<Boolean> ci) {
        var scope = LivePhase.scope();
        if (scope != null && ci.getReturnValueZ()) scope.recordTransfer();
        OperationHooks.move(level, scope, ci.getReturnValueZ());
    }
}

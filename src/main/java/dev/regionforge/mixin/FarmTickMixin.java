package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.FarmlandWaterManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = FarmBlock.class, remap = false)
abstract class FarmTickMixin {
    @Redirect(method = "m_53258_", at = @At(value = "INVOKE",
            target = "Lnet/minecraftforge/common/FarmlandWaterManager;hasBlockWaterTicket(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z"))
    private static boolean regionforge$ticket(LevelReader level, BlockPos pos) {
        var scope = LivePhase.scope();
        return scope == null ? FarmlandWaterManager.hasBlockWaterTicket(level, pos)
                : scope.call(FARMLAND_WATER, () -> FarmlandWaterManager.hasBlockWaterTicket(level, pos));
    }

    @Inject(method = "m_269406_", at = @At("HEAD"), cancellable = true)
    private static void regionforge$convert(Entity entity, BlockState state, Level level, BlockPos pos, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        scope.check(level);
        scope.perform(FARMLAND_DIRT, () -> FarmBlock.turnToDirt(entity, state, level, pos));
        ci.cancel();
    }
}

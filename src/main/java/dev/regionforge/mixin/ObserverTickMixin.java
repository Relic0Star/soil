package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = ObserverBlock.class, remap = false)
abstract class ObserverTickMixin {
    @Shadow protected abstract void m_55088_(Level level, BlockPos pos, BlockState state);

    @Redirect(method = "m_213897_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;m_186460_(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;I)V"))
    private void regionforge$pulse(ServerLevel level, BlockPos pos, Block block, int delay) {
        var scope = LivePhase.scope();
        if (scope == null) level.scheduleTick(pos, block, delay);
        else {
            scope.check(level);
            scope.perform(CIRCUIT_SCHEDULE, () -> level.scheduleTick(pos, block, delay));
        }
    }

    @Redirect(method = "m_213897_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/ObserverBlock;m_55088_(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V"))
    private void regionforge$notify(ObserverBlock observer, Level level, BlockPos pos, BlockState state) {
        var scope = LivePhase.scope();
        if (scope == null) m_55088_(level, pos, state);
        else {
            scope.check(level);
            scope.perform(CIRCUIT_UPDATE, () -> m_55088_(level, pos, state));
        }
    }
}

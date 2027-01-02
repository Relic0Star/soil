package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.ticks.TickPriority;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = DiodeBlock.class, remap = false)
abstract class DiodeTickMixin {
    @Redirect(method = "m_213897_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;m_186464_(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;ILnet/minecraft/world/ticks/TickPriority;)V"))
    private void regionforge$shortPulse(ServerLevel level, BlockPos pos, Block type, int delay, TickPriority priority) {
        var scope = LivePhase.scope();
        if (scope == null) level.scheduleTick(pos, type, delay, priority);
        else {
            scope.check(level);
            scope.perform(CIRCUIT_SCHEDULE, () -> level.scheduleTick(pos, type, delay, priority));
        }
    }
}

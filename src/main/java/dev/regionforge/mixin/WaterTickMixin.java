package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.Map;
import java.util.function.Function;

@Mixin(value = FlowingFluid.class, remap = false)
abstract class WaterTickMixin {
    @Shadow protected abstract void m_6364_(LevelAccessor level, BlockPos pos, BlockState block,
                                             Direction side, FluidState fluid);

    @Inject(method = "m_6292_", at = @At("HEAD"))
    private void regionforge$actualFluidTick(Level world, BlockPos pos, FluidState state, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope != null) {
            scope.check(world);
            scope.recordFluid();
        }
    }

    // A spread may replace a block, drop its inventory, waterlog it or trigger
    // a chain of neighbour changes. Delegate the whole effect, not just setBlock.
    @Inject(method = "m_6364_", at = @At("HEAD"), cancellable = true)
    private void regionforge$spread(LevelAccessor level, BlockPos pos, BlockState block,
                                    Direction side, FluidState fluid, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        scope.check((Level) level);
        scope.perform(WATER_SPREAD, () -> m_6364_(level, pos, block, side, fluid));
        ci.cancel();
    }

    @Redirect(method = "m_6292_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;m_186469_(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/material/Fluid;I)V"))
    private void regionforge$reschedule(Level level, BlockPos pos, Fluid type, int delay) {
        var scope = LivePhase.scope();
        if (scope == null) level.scheduleTick(pos, type, delay);
        else {
            scope.check(level);
            scope.perform(WATER_SCHEDULE, () -> level.scheduleTick(pos, type, delay));
        }
    }

    @Redirect(method = "m_6292_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;m_46672_(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;)V"))
    private void regionforge$update(Level level, BlockPos pos, Block block) {
        var scope = LivePhase.scope();
        if (scope == null) level.updateNeighborsAt(pos, block);
        else {
            scope.check(level);
            scope.perform(WATER_NEIGHBORS, () -> level.updateNeighborsAt(pos, block));
        }
    }

    // Fluids are global singletons even across dimensions. Never hold a
    // cache lock during a shape calculation that could need the level owner.
    @Redirect(method = "m_7999_", at = @At(value = "INVOKE",
            target = "Ljava/util/Map;computeIfAbsent(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;"))
    private Object regionforge$shape(Map<Object,Object> shapes, Object key, Function<Object,Object> compute) {
        synchronized (shapes) {
            var cached = shapes.get(key);
            if (cached != null) return cached;
        }
        Object value = compute.apply(key);
        if (value == null) return null;
        synchronized (shapes) {
            Object previous = shapes.putIfAbsent(key, value);
            return previous == null ? value : previous;
        }
    }
}

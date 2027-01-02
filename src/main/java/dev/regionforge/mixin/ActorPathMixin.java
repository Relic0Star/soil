package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Only for extended or unidentified installations. Keep the original traversal,
 * including its mutable cursor, null results and both stages of the fluid query. */
@Mixin(value = WalkNodeEvaluator.class, remap = false, priority = 900)
abstract class ActorPathMixin {
    @Unique private static LivePhase.Scope regionforge$pathState(BlockState state, BlockGetter world) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockModSet() || state == Blocks.AIR.defaultBlockState() || scope.stockState(state))
            return null;
        if (world instanceof Level level) scope.check(level);
        return scope;
    }

    @Unique private static LivePhase.Scope regionforge$pathLiquid(FluidState state, BlockGetter world) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockModSet() || state == Fluids.EMPTY.defaultFluidState()) return null;
        // getType reads the stored Fluid on a stock FluidState. Asking a
        // custom fluid for its FluidType here would itself invoke a mod.
        if (state.getClass() == FluidState.class) {
            var fluid = state.getType();
            if (fluid == Fluids.WATER || fluid == Fluids.FLOWING_WATER
                    || fluid == Fluids.LAVA || fluid == Fluids.FLOWING_LAVA) return null;
        }
        if (world instanceof Level level) scope.check(level);
        return scope;
    }

    @Redirect(method = "m_77643_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;getBlockPathType(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Mob;)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;"))
    private static BlockPathTypes regionforge$pathBlock(BlockState state, BlockGetter world, BlockPos pos, Mob mob) {
        var scope = regionforge$pathState(state, world);
        if (scope == null) return state.getBlockPathType(world, pos, mob);
        return scope.call(PATH_BLOCK, state, () -> state.getBlockPathType(world, pos, mob));
    }

    @Redirect(method = "m_77643_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;m_60795_()Z"))
    private static boolean regionforge$pathAir(BlockState state, BlockGetter world, BlockPos pos) {
        var scope = regionforge$pathState(state, world);
        return scope == null ? state.isAir() : scope.call(PATH_BLOCK, state, state::isAir);
    }

    @Redirect(method = "m_77643_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;m_60647_(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/pathfinder/PathComputationType;)Z"))
    private static boolean regionforge$pathFindable(BlockState state, BlockGetter world, BlockPos pos, PathComputationType kind) {
        var scope = regionforge$pathState(state, world);
        if (scope == null) return state.isPathfindable(world, pos, kind);
        return scope.call(PATH_BLOCK, state, () -> state.isPathfindable(world, pos, kind));
    }

    @Redirect(method = "m_77643_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/material/FluidState;getBlockPathType(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Mob;Z)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;"))
    private static BlockPathTypes regionforge$pathFluid(FluidState state, BlockGetter world, BlockPos pos, Mob mob, boolean passable) {
        var scope = regionforge$pathLiquid(state, world);
        if (scope == null) return state.getBlockPathType(world, pos, mob, passable);
        return scope.call(PATH_FLUID, state, () -> state.getBlockPathType(world, pos, mob, passable));
    }

    @Redirect(method = "m_77607_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;getAdjacentBlockPathType(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Mob;Lnet/minecraft/world/level/pathfinder/BlockPathTypes;)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;"))
    private static BlockPathTypes regionforge$adjacentBlock(BlockState state, BlockGetter world, BlockPos pos, Mob mob, BlockPathTypes type) {
        var scope = regionforge$pathState(state, world);
        if (scope == null) return state.getAdjacentBlockPathType(world, pos, mob, type);
        return scope.call(PATH_BLOCK, state, () -> state.getAdjacentBlockPathType(world, pos, mob, type));
    }

    @Redirect(method = "m_77607_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/material/FluidState;getAdjacentBlockPathType(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Mob;Lnet/minecraft/world/level/pathfinder/BlockPathTypes;)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;"))
    private static BlockPathTypes regionforge$adjacentFluid(FluidState state, BlockGetter world, BlockPos pos, Mob mob, BlockPathTypes type) {
        var scope = regionforge$pathLiquid(state, world);
        if (scope == null) return state.getAdjacentBlockPathType(world, pos, mob, type);
        return scope.call(PATH_FLUID, state, () -> state.getAdjacentBlockPathType(world, pos, mob, type));
    }
}

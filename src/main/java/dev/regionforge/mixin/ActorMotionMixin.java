package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import java.util.function.BiPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.fluids.FluidType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Guard the actual virtual calls. A movement callback can change an
 * entity's fire state, position or stack after the tick was admitted. */
@Mixin(value = Entity.class, remap = false, priority = 900)
abstract class ActorMotionMixin {
    // The eye box scan uses its own predicate, outside BlockCollisions.
    // Preserve its short circuits. Ordinary air costs no owner handoff.
    @Redirect(method = "lambda$isInWall$11(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/core/BlockPos;)Z",
            require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;m_60795_()Z"))
    private boolean regionforge$wallAir(BlockState state) {
        var scope = LivePhase.scope();
        if (scope == null || state == Blocks.AIR.defaultBlockState() || scope.stockState(state)) return state.isAir();
        scope.check(((Entity) (Object) this).level());
        return scope.call(MOTION_AIR, state, state::isAir);
    }

    @Redirect(method = "lambda$isInWall$11(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/core/BlockPos;)Z",
            require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;m_60828_(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean regionforge$wallSuffocates(BlockState state, BlockGetter world, BlockPos pos) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockState(state)) return state.isSuffocating(world, pos);
        scope.check(((Entity) (Object) this).level());
        return scope.call(SUFFOCATION, state, () -> state.isSuffocating(world, pos));
    }

    @Redirect(method = "lambda$isInWall$11(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/core/BlockPos;)Z",
            require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;m_60812_(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/shapes/VoxelShape;"))
    private VoxelShape regionforge$wallShape(BlockState state, BlockGetter world, BlockPos pos) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockState(state)) return state.getCollisionShape(world, pos);
        scope.check(((Entity) (Object) this).level());
        return scope.call(COLLISION_SHAPE, state, () -> state.getCollisionShape(world, pos));
    }

    // These are two independent predicates: playing the extinguish sound
    // and applying fire immunity. Preserve their order and short circuits.
    @Redirect(method = "m_6478_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/Entity;isInFluidType(Ljava/util/function/BiPredicate;)Z"))
    private boolean regionforge$moveFire(Entity entity, BiPredicate<FluidType, Double> test) {
        return LivePhase.fluidPredicate(entity, test);
    }

    // This is the collision response, separate from fall damage and stepOn.
    @Redirect(method = "m_6478_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/Block;m_5548_(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;)V"))
    private void regionforge$afterFall(Block block, BlockGetter world, Entity entity) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockBlock(block)) {
            block.updateEntityAfterFallOn(world, entity);
            return;
        }
        scope.check(entity.level());
        scope.perform(LANDING_RESPONSE, () -> block.updateEntityAfterFallOn(world, entity));
    }

    @Redirect(method = "m_6041_()F", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/Block;m_49961_()F"))
    private float regionforge$speed(Block block) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockBlock(block)) return block.getSpeedFactor();
        scope.check(((Entity) (Object) this).level());
        return scope.call(SPEED_FACTOR, block, block::getSpeedFactor);
    }

    // Keep both vanilla queries and their order, including the support block
    // lookup even when the first factor will take precedence.
    @Redirect(method = "m_20098_()F", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/Block;m_49964_()F"))
    private float regionforge$jumpFactor(Block block) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockBlock(block)) return block.getJumpFactor();
        scope.check(((Entity) (Object) this).level());
        return scope.call(JUMP_FACTOR, block, block::getJumpFactor);
    }

    // Eye immersion is computed outside the body and current scans. The
    // fluid's height and its type supplier are both mod extension points.
    @Redirect(method = "m_20323_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/material/FluidState;m_76155_(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)F"))
    private float regionforge$eyeHeight(FluidState state, BlockGetter world, BlockPos pos) {
        var scope = LivePhase.scope();
        if (scope == null || state == Fluids.EMPTY.defaultFluidState()) return state.getHeight(world, pos);
        scope.check(((Entity) (Object) this).level());
        return scope.call(FLUID_HEIGHT, state, () -> state.getHeight(world, pos));
    }

    @Redirect(method = "m_20323_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/material/FluidState;getFluidType()Lnet/minecraftforge/fluids/FluidType;"))
    private FluidType regionforge$eyeType(FluidState state) {
        return LivePhase.fluidType((Entity) (Object) this, state);
    }
}

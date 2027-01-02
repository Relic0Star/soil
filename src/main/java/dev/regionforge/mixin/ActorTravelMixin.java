package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import java.util.Optional;
import java.util.function.BiPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.fluids.FluidType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** LivingEntity checks Forge fluids again after Entity.baseTick, and
 * selects its travel behaviour independently of dropped item movement. */
@Mixin(value = LivingEntity.class, remap = false, priority = 900)
abstract class ActorTravelMixin {
    @Shadow private void m_21315_() { throw new AssertionError(); }

    // The previous hand/armor snapshot can still hold a mod stack after
    // the current slot has been cleared. Detect, notify, copy and sync it
    // on one owner lease, without a second slot or capability inspection.
    @Redirect(method = "m_8119_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/LivingEntity;m_21315_()V"))
    private void regionforge$equipment(LivingEntity entity) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockModSet()) {
            m_21315_();
            return;
        }
        scope.check(entity.level());
        scope.perform(EQUIPMENT, this::m_21315_);
    }

    // The Forge helper queries the eye fluid's canDrownIn, posts both
    // breathing events and consumes their results. Keep this a single call,
    // even in air where there may still be a LivingBreatheEvent listener.
    @Redirect(method = "m_6075_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraftforge/common/ForgeHooks;onLivingBreathe(Lnet/minecraft/world/entity/LivingEntity;II)V"))
    private void regionforge$livingBreathe(LivingEntity entity, int consume, int refill) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockModSet()) {
            ForgeHooks.onLivingBreathe(entity, consume, refill);
            return;
        }
        scope.check(entity.level());
        scope.perform(BREATHING, () -> ForgeHooks.onLivingBreathe(entity, consume, refill));
    }

    // Forge can search the entire bounding box, including a mod ladder
    // next to vanilla air. Preserve its choice of position and iteration order.
    @Redirect(method = "m_6147_()Z", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraftforge/common/ForgeHooks;isLivingOnLadder(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/LivingEntity;)Ljava/util/Optional;"))
    private Optional<BlockPos> regionforge$ladder(BlockState state, Level world, BlockPos pos, LivingEntity entity) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockModSet()) return ForgeHooks.isLivingOnLadder(state, world, pos, entity);
        scope.check(world);
        return scope.call(CLIMB_CHECK, () -> ForgeHooks.isLivingOnLadder(state, world, pos, entity));
    }

    @Redirect(method = "m_21297_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;isScaffolding(Lnet/minecraft/world/entity/LivingEntity;)Z"))
    private boolean regionforge$scaffold(BlockState state, LivingEntity entity) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockState(state)) return state.isScaffolding(entity);
        scope.check(entity.level());
        return scope.call(SCAFFOLD_CHECK, state, () -> state.isScaffolding(entity));
    }

    @Redirect(method = "m_6135_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraftforge/common/ForgeHooks;onLivingJump(Lnet/minecraft/world/entity/LivingEntity;)V"))
    private void regionforge$jumpEvent(LivingEntity entity) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockModSet()) {
            ForgeHooks.onLivingJump(entity);
            return;
        }
        scope.check(entity.level());
        scope.perform(JUMP_EVENT, () -> ForgeHooks.onLivingJump(entity));
    }

    @Redirect(method = "m_6075_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/LivingEntity;isInFluidType(Ljava/util/function/BiPredicate;)Z"))
    private boolean regionforge$livingFire(LivingEntity entity, BiPredicate<FluidType, Double> test) {
        return LivePhase.fluidPredicate(entity, test);
    }

    @Redirect(method = "m_7023_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/LivingEntity;isInFluidType(Lnet/minecraft/world/level/material/FluidState;)Z"))
    private boolean regionforge$travelCheck(LivingEntity entity, FluidState fluid) {
        var scope = LivePhase.scope();
        if (scope == null || fluid == Fluids.EMPTY.defaultFluidState()) return entity.isInFluidType(fluid);
        scope.check(entity.level());
        return scope.call(FLUID_PREDICATE, fluid, () -> entity.isInFluidType(fluid));
    }

    @Redirect(method = "m_7023_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/material/FluidState;getFluidType()Lnet/minecraftforge/fluids/FluidType;"))
    private FluidType regionforge$travelType(FluidState state) {
        return LivePhase.fluidType((LivingEntity) (Object) this, state);
    }

    @Redirect(method = "m_7023_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/LivingEntity;moveInFluid(Lnet/minecraft/world/level/material/FluidState;Lnet/minecraft/world/phys/Vec3;D)Z"))
    private boolean regionforge$travelFluid(LivingEntity entity, FluidState fluid, Vec3 input, double gravity) {
        var scope = LivePhase.scope();
        if (scope == null) return entity.moveInFluid(fluid, input, gravity);
        scope.check(entity.level());
        return scope.call(FLUID_MOVE, fluid, () -> entity.moveInFluid(fluid, input, gravity));
    }

    @Redirect(method = "m_7023_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;getFriction(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)F"))
    private float regionforge$travelFriction(BlockState state, LevelReader world, BlockPos pos, Entity entity) {
        return LivePhase.friction(state, world, pos, entity);
    }
}

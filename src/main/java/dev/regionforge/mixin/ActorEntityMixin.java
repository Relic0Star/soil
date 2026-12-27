package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.server.level.ServerLevel;
import dev.regionforge.runtime.TrackingWindow;
import dev.regionforge.core.TrackingFrame;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Entity.class, remap = false)
abstract class ActorEntityMixin implements TrackingWindow.Positioned {
    @Unique private volatile TrackingFrame.Validity regionforge$positionWindow;
    @Unique private double regionforge$startX, regionforge$startZ;

    @Override public void regionforge$watch(TrackingFrame.Validity valid, double x, double z) {
        var previous = regionforge$positionWindow;
        if (previous != null && previous != valid) previous.invalidate();
        regionforge$startX = x;
        regionforge$startZ = z;
        regionforge$positionWindow = valid;
    }
    @Inject(method="m_20343_",at=@At("HEAD"))
    private void regionforge$move(double x, double y, double z, CallbackInfo ci) {
        var token = regionforge$positionWindow;
        if (token != null) {
            token.moved(regionforge$startX,regionforge$startZ,x,z);
            if (!token.valid()) regionforge$positionWindow = null;
        }
    }

    // Forge 47.4.32 clears both maps and applies currents before this point.
    // The remaining operations on an empty map multiply fallDistance by 1,
    // cannot extinguish fire, and return false. Never bypass a fluid scan.
    @Inject(method = "m_20073_", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/entity/Entity;m_20074_()V"), cancellable = true, require = 0)
    private void regionforge$afterCurrents(CallbackInfoReturnable<Boolean> cir) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.emptyFluidFinish()) return;
        var entity = (Entity) (Object) this;
        if (!(entity.level() instanceof ServerLevel level) || level.getClass() != ServerLevel.class
                || entity.isInFluidType() || !Float.isFinite(entity.fallDistance)) return;
        engine.recordDryFinish(LivePhase.scope() != null);
        cir.setReturnValue(false);
    }

    @Shadow private boolean m_286065_(BlockPos pos, BlockState state, boolean sound, boolean event, Vec3 motion) {
        throw new AssertionError();
    }

    // A grounded step normally plays a sound and dispatches STEP. Run the
    // complete vanilla helper once under the same exclusive owner handoff.
    // Single-effect steps and silent entities keep the individual hooks.
    @Inject(method = "m_286065_", at = @At("HEAD"), cancellable = true)
    private void regionforge$pairedStep(BlockPos pos, BlockState state, boolean sound, boolean event, Vec3 motion,
                                        CallbackInfoReturnable<Boolean> cir) {
        if (!sound || !event) return;
        var scope = LivePhase.scope();
        if (scope == null) return;
        var entity = (Entity) (Object) this;
        if (!entity.onGround() || entity.isSilent() || entity.isSwimming() || state.isAir()) return;
        scope.check(entity.level());
        cir.setReturnValue(scope.call(() -> m_286065_(pos, state, sound, event, motion)));
    }

    @Inject(method = "m_142467_", at = @At("HEAD"), cancellable = true)
    private void regionforge$remove(Entity.RemovalReason reason, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        Entity entity = (Entity) (Object) this;
        scope.check(entity.level());
        scope.perform(() -> entity.setRemoved(reason));
        ci.cancel();
    }

    @Redirect(method = "m_20101_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;m_60682_(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)V"))
    private void regionforge$inside(BlockState state, Level level, BlockPos pos, Entity entity) {
        var scope = LivePhase.scope();
        if (scope == null || state.isAir() || state.getBlock().getClass() == Block.class) {
            state.entityInside(level, pos, entity);
            return;
        }
        scope.check(level);
        scope.perform(() -> state.entityInside(level, pos, entity));
    }

    @Redirect(method = "m_6478_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;m_141947_(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/Entity;)V"))
    private void regionforge$step(Block block, Level level, BlockPos pos, BlockState state, Entity entity) {
        var scope = LivePhase.scope();
        if (scope == null || block.getClass() == Block.class || block == Blocks.GRASS_BLOCK) {
            block.stepOn(level, pos, state, entity);
            return;
        }
        scope.check(level);
        scope.perform(() -> block.stepOn(level, pos, state, entity));
    }

    @Redirect(method = "m_7840_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;m_142072_(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;F)V"))
    private void regionforge$fall(Block block, Level level, BlockState state, BlockPos pos, Entity entity, float distance) {
        var scope = LivePhase.scope();
        if (scope == null) block.fallOn(level, state, pos, entity, distance);
        else {
            scope.check(level);
            scope.perform(() -> block.fallOn(level, state, pos, entity, distance));
        }
    }
}

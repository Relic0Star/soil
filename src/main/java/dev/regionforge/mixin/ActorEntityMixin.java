package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.RegionForge;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.server.level.ServerLevel;
import dev.regionforge.runtime.TrackingWindow;
import dev.regionforge.core.TrackingFrame;
import dev.regionforge.core.DryVolume;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;
import java.util.function.Predicate;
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

    @Redirect(method = "m_6075_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/Entity;m_20073_()Z"))
    private boolean regionforge$bodyFluid(Entity entity) {
        return LivePhase.tickFluids(entity);
    }

    // After touchingUnloadedChunk, the deflated AABB, all six integer
    // bounds and the first isPushedByFluid call. The original loop returns
    // without side effects when every fluid type is air. Fall back for an
    // uncertain range, any non-air palette entry, or changed local layout.
    @Inject(method = "updateFluidHeightAndDoFluidPushing(Ljava/util/function/Predicate;)V",
            at = @At(value="NEW", target="net/minecraft/core/BlockPos$MutableBlockPos", ordinal=0),
            cancellable=true, require=0, locals=LocalCapture.CAPTURE_FAILSOFT)
    private void regionforge$dry(Predicate<FluidState> filter, CallbackInfo ci, AABB box,
                                 int x0,int x1,int y0,int y1,int z0,int z1) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.drySections()) return;
        Entity entity = (Entity) (Object) this;
        if (!(entity.level() instanceof ServerLevel level) || level.getClass()!=ServerLevel.class || level.isDebug()) return;
        var scope = LivePhase.scope();
        if (scope == null ? Thread.currentThread()!=((LevelOwnerAccess)level).regionforge$getLevelThread()
                          : !scope.owns(level)) return;
        if (!DryVolume.small(x0,x1,y0,y1,z0,z1) || level.isOutsideBuildHeight(y0)
                || level.isOutsideBuildHeight(y1-1)
                || !(level.getChunkForCollisions(x0>>4,z0>>4) instanceof LevelChunk chunk)
                || chunk.getClass()!=LevelChunk.class || chunk.getLevel()!=level) {
            engine.dryFallback();
            return;
        }
        int last = level.getSectionIndex(y1-1);
        for (int i=level.getSectionIndex(y0); i<=last; i++) {
            var section = chunk.getSection(i);
            if (section.getClass()!=LevelChunkSection.class || (!section.hasOnlyAir()
                    && section.maybeHas(s -> !s.getFluidState().getFluidType().isAir()))) {
                engine.dryFallback();
                return;
            }
        }
        var check = engine.dryCheck();
        if (!check.ready()) {
            if (check.checkNext()) {
                boolean dry = true;
                var pos = new BlockPos.MutableBlockPos();
                for (int x=x0;x<x1;x++) for (int y=y0;y<y1;y++) for (int z=z0;z<z1;z++)
                    dry &= level.getFluidState(pos.set(x,y,z)).getFluidType().isAir();
                check.complete(dry);
                if (!dry) RegionForge.LOG.error("[RegionForge] Fluid volume mismatch. Using the original scan until restart.");
            }
            return;
        }
        engine.dryHit(scope!=null,(x1-x0)*(y1-y0)*(z1-z0));
        ci.cancel();
    }

    // Forge 47.4.32 clears both maps and applies currents before this point.
    // The remaining operations on an empty map multiply fallDistance by 1,
    // cannot extinguish fire, and return false. This hook only handles the final reductions.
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
    // The helper starts with a virtual isAir call, even for a single effect.
    // Run the original helper once for a custom state, without pretesting it.
    @Inject(method = "m_286065_", at = @At("HEAD"), cancellable = true)
    private void regionforge$pairedStep(BlockPos pos, BlockState state, boolean sound, boolean event, Vec3 motion,
                                        CallbackInfoReturnable<Boolean> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        var entity = (Entity) (Object) this;
        if (scope.stockState(state) && (!sound || !event || !entity.onGround()
                || entity.isSilent() || entity.isSwimming() || state.isAir())) return;
        scope.check(entity.level());
        cir.setReturnValue(scope.call(STEP_EFFECT, state, () -> m_286065_(pos, state, sound, event, motion)));
    }

    @Inject(method = "m_142467_", at = @At("HEAD"), cancellable = true)
    private void regionforge$remove(Entity.RemovalReason reason, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        Entity entity = (Entity) (Object) this;
        scope.check(entity.level());
        scope.perform(ENTITY_REMOVE, () -> entity.setRemoved(reason));
        ci.cancel();
    }

    @Redirect(method = "m_20101_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;m_60682_(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)V"))
    private void regionforge$inside(BlockState state, Level level, BlockPos pos, Entity entity) {
        var scope = LivePhase.scope();
        // checkInsideBlocks does not call isAir before entityInside.
        if (scope == null || state == Blocks.AIR.defaultBlockState()
                || scope.stockState(state) && (state.getBlock().getClass() == Block.class || state.isAir())) {
            state.entityInside(level, pos, entity);
            return;
        }
        scope.check(level);
        scope.perform(ENTITY_INSIDE, () -> state.entityInside(level, pos, entity));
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
        scope.perform(STEP_ON, () -> block.stepOn(level, pos, state, entity));
    }

    @Redirect(method = "m_7840_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;m_142072_(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;F)V"))
    private void regionforge$fall(Block block, Level level, BlockState state, BlockPos pos, Entity entity, float distance) {
        var scope = LivePhase.scope();
        if (scope == null) block.fallOn(level, state, pos, entity, distance);
        else {
            scope.check(level);
            scope.perform(FALL_ON, () -> block.fallOn(level, state, pos, entity, distance));
        }
    }
}

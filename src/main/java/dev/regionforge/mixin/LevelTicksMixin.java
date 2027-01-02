package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.PreparedQueue;
import dev.regionforge.runtime.TickPreparation;
import dev.regionforge.runtime.ScheduledCallbacks;
import dev.regionforge.runtime.OperationHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import java.util.Comparator;
import java.util.Queue;
import java.util.function.BiConsumer;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Preserve vanilla collection, quota, tie breaking, de-duplication and save
 * semantics. Only explicitly supported full callback waves may run in regions. */
@Mixin(value = LevelTicks.class, remap = false)
abstract class LevelTicksMixin<T> {
    @Shadow @Final private static Comparator<LevelChunkTicks<?>> f_193199_; // CONTAINER_DRAIN_ORDER
    @Shadow @Final private Queue<LevelChunkTicks<T>> f_193204_; // containersToTick
    @Shadow @Final private Queue<ScheduledTick<T>> f_193205_; // toRunThisTick
    @Shadow private void m_193218_(long time, int limit) { throw new AssertionError(); }
    @Shadow private void m_193272_(BiConsumer<BlockPos,T> visitor) { throw new AssertionError(); }
    @Unique private ScheduledCallbacks<T> regionforge$live;

    @Unique private boolean regionforge$stockQueues(LevelTicks<T> owner) {
        return owner.getClass() == LevelTicks.class
                && PreparedQueue.supportsTickQueues(f_193204_, f_193199_, f_193205_);
    }

    @Redirect(method = "m_193225_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/ticks/LevelTicks;m_193272_(Ljava/util/function/BiConsumer;)V"))
    private void regionforge$callbacks(LevelTicks<T> self, BiConsumer<BlockPos,T> visitor) {
        var engine = RegionForge.engine();
        var prepared = engine == null || !regionforge$stockQueues(self)
                ? null : ScheduledCallbacks.plan(engine, self, f_193205_);
        if (engine != null) visitor = OperationHooks.scheduled(engine, self, visitor);
        if (prepared == null) {
            m_193272_(visitor);
            return;
        }
        // Let vanilla poll the validated ArrayDeque and maintain its run list.
        // The original, typed callbacks are invoked once below, never retried.
        m_193272_((pos, type) -> {});
        regionforge$live = prepared;
        try { prepared.run(visitor); }
        finally { regionforge$live = null; }
    }

    @Inject(method = "m_183588_", at = @At("HEAD"), cancellable = true)
    private void regionforge$remaining(BlockPos pos, T type, CallbackInfoReturnable<Boolean> cir) {
        if (regionforge$live != null) cir.setReturnValue(regionforge$live.remaining(pos, type));
    }

    @Redirect(method = "m_193221_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/ticks/LevelTicks;m_193218_(JI)V"))
    private void regionforge$drain(LevelTicks<T> self, long time, int limit) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.tracksTickQueues() || !regionforge$stockQueues(self)
                || f_193204_.isEmpty()) {
            m_193218_(time, limit);
            return;
        }
        var prepared = TickPreparation.stage(engine, self, f_193204_, time, limit - f_193205_.size());
        try { m_193218_(time, limit); }
        finally { if (prepared != null) prepared.restore(); }
    }
}

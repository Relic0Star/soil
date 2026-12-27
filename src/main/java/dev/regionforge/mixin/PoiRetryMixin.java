package dev.regionforge.mixin;

import dev.regionforge.runtime.LivePhase;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * A retry created on an earlier owner tick keeps a reference to that
 * tick's unwrapped level random. Replacing Level.random on entry to a
 * live phase cannot update the reference. Choose the source at draw time.
 */
@Mixin(targets = "net.minecraft.world.entity.ai.behavior.AcquirePoi$JitteredLinearRetry", remap = false)
abstract class PoiRetryMixin {
    @Redirect(method = "m_22380_(J)V", require = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/RandomSource;m_188503_(I)I"))
    private int regionforge$retry(RandomSource retained, int bound) {
        var scope = LivePhase.scope();
        return scope == null ? retained.nextInt(bound) : scope.retryDelay(bound);
    }
}

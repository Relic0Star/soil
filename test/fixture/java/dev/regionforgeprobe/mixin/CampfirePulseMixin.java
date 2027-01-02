package dev.regionforgeprobe.mixin;

import dev.regionforge.core.IndependentRegions;
import dev.regionforgeprobe.CampfirePulseProbe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = IndependentRegions.Resident.class, remap = false)
abstract class CampfirePulseMixin {
    @Shadow public abstract IndependentRegions.Snapshot<?, ?> snapshot();

    // Only the final return is after both publication and release of the scheduler lock.
    @Inject(method = "advance(J)V", at = @At("TAIL"), require = 1, allow = 1)
    private void regionforgeprobe$published(long generation, CallbackInfo ci) {
        CampfirePulseProbe.published(snapshot());
    }
}

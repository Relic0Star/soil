package dev.regionforgeprobe.mixin;

import dev.regionforge.core.CookWindow;
import dev.regionforge.core.RegionMailbox;
import dev.regionforgeprobe.FurnacePulseProbe;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "dev.regionforge.runtime.FurnaceClocks$Frame", remap = false)
abstract class FurnacePulseMixin {
    @Shadow @Final private RegionMailbox.Location<?> location;
    @Shadow @Final private CookWindow[] windows;
    @Unique private int regionforgeprobe$step;
    @Unique private long regionforgeprobe$begin;

    @Inject(method = "compute()V", at = @At("HEAD"), require = 1, allow = 1)
    private void regionforgeprobe$start(CallbackInfo ci) {
        regionforgeprobe$begin = FurnacePulseProbe.begin();
    }

    @Inject(method = "compute()V", at = @At("RETURN"), require = 1, allow = 1)
    private void regionforgeprobe$published(CallbackInfo ci) {
        FurnacePulseProbe.published(location, windows, ++regionforgeprobe$step, regionforgeprobe$begin);
    }
}

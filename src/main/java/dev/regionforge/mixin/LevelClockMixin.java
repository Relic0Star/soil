package dev.regionforge.mixin;

import dev.regionforge.runtime.DimensionTicks;
import dev.regionforge.runtime.OperationHooks;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ServerLevel.class, remap = false)
abstract class LevelClockMixin {
    // Derived levels read the overworld's time. Publish the new game time
    // and run scheduled server functions before starting any sibling tick.
    @Inject(method = "m_8809_", at = @At("RETURN"))
    private void regionforge$releaseClock(CallbackInfo ci) {
        DimensionTicks.clockAdvanced((ServerLevel) (Object) this);
        OperationHooks.dimension((ServerLevel) (Object) this);
    }
}

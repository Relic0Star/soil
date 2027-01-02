package dev.regionforgeprobe.mixin;

import dev.regionforgeprobe.FurnacePulseProbe;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Observe the actual Forge burn result, not just the later END event. */
@Mixin(value = AbstractFurnaceBlockEntity.class, remap = false)
abstract class FurnaceEffectMixin {
    @Inject(method = "m_266209_", at = @At("RETURN"), require = 1)
    private void regionforgeprobe$burned(CallbackInfoReturnable<Boolean> ci) {
        if (ci.getReturnValueZ()) FurnacePulseProbe.burned((AbstractFurnaceBlockEntity) (Object) this);
    }
}

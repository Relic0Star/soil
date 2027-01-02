package dev.regionforgeprobe.mixin;

import dev.regionforgeprobe.MergeProbe;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ItemEntity.class, remap = false, priority = 800)
abstract class MergeProbeMixin {
    @Inject(method = "m_8119_()V", at = @At("HEAD"), require = 1, allow = 1)
    private void regionforgeprobe$passenger(CallbackInfo ci) {
        MergeProbe.passenger((ItemEntity) (Object) this);
    }

    @Inject(method = "m_32069_()V", at = @At("HEAD"), require = 1, allow = 1)
    private void regionforgeprobe$mergeHead(CallbackInfo ci) {
        MergeProbe.head();
    }

    @Inject(method = "m_32069_()V", at = @At("RETURN"), require = 1)
    private void regionforgeprobe$mergeReturn(CallbackInfo ci) {
        MergeProbe.returned();
    }
}

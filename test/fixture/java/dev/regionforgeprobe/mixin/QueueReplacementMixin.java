package dev.regionforgeprobe.mixin;

import dev.regionforgeprobe.QueueReplacementProbe;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = LevelChunkTicks.class, remap = false)
abstract class QueueReplacementMixin<T> {
    @SuppressWarnings("unchecked")
    @Inject(method = "m_193195_()Lnet/minecraft/world/ticks/ScheduledTick;", at = @At("RETURN"), require = 1, allow = 1)
    private void regionforgeprobe$replace(CallbackInfoReturnable<ScheduledTick<T>> cir) {
        QueueReplacementProbe.polled((LevelChunkTicks<T>) (Object) this, cir.getReturnValue());
    }
}

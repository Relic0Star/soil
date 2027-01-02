package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = LivingEntity.class, remap = false)
abstract class ActorDamageMixin {
    @Inject(method = "m_6469_", at = @At("HEAD"), cancellable = true)
    private void regionforge$damage(DamageSource cause, float damage, CallbackInfoReturnable<Boolean> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        var entity = (LivingEntity) (Object) this;
        scope.check(entity.level());
        cir.setReturnValue(scope.call(ENTITY_DAMAGE, () -> entity.hurt(cause, damage)));
    }
}

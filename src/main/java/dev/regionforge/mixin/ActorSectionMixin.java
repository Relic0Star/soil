package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.entity.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.world.level.entity.PersistentEntitySectionManager$Callback", remap = false)
abstract class ActorSectionMixin {
    @Shadow @Final private EntityAccess f_157609_;
    @Shadow private long f_157610_;

    @Inject(method = "m_142044_", at = @At("HEAD"), cancellable = true)
    private void regionforge$moveSection(CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null || SectionPos.asLong(f_157609_.blockPosition()) == f_157610_) return;
        scope.perform(ENTITY_MOVE, ((EntityInLevelCallback) (Object) this)::onMove);
        ci.cancel();
    }
}

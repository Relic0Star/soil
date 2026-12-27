package dev.regionforge.mixin;

import dev.regionforge.runtime.LivePhase;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ItemEntity.class, remap = false)
abstract class ItemMergeMixin {
    @Inject(method = "m_32069_", at = @At("HEAD"), cancellable = true)
    private void regionforge$deferSearch(CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        var item = (ItemEntity) (Object) this;
        scope.check(item.level());
        if (!scope.deferMerge(item)) scope.perform(((ItemMergeAccess) item)::regionforge$scan);
        ci.cancel();
    }
}

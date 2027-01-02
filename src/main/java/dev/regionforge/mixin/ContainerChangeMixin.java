package dev.regionforge.mixin;

import dev.regionforge.runtime.CampfireClocks;
import dev.regionforge.runtime.LivePhase;
import dev.regionforge.runtime.OperationHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = BlockEntity.class, remap = false)
abstract class ContainerChangeMixin implements OperationHooks.TypedBlockEntity {
    @Shadow @Final private BlockEntityType<?> f_58855_;
    @Override public final BlockEntityType<?> regionforge$rawType() { return f_58855_; }

    // Only an owner-side job creates a token. Removal revokes it even on same-tick reattachment.
    @Unique private volatile Object regionforge$lifetime;
    @Override public final Object regionforge$lifetime() {
        Object token = regionforge$lifetime;
        if (token == null) regionforge$lifetime = token = new Object();
        return token;
    }

    @Shadow protected static void m_155232_(Level level, BlockPos pos, BlockState state) { throw new AssertionError(); }

    @Inject(method = {"m_7651_()V", "onChunkUnloaded()V"}, at = @At("HEAD"), require = 2)
    private void regionforge$invalidateBinding(CallbackInfo ci) {
        if (regionforge$lifetime != null) regionforge$lifetime = null;
        if (this instanceof CampfireClocks.Attached holder) {
            var lease = holder.regionforge$fire();
            if (lease != null) lease.abandon();
        }
    }

    @Inject(method = "m_155232_", at = @At("HEAD"), cancellable = true)
    private static void regionforge$dirty(Level level, BlockPos pos, BlockState state, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        scope.check(level);
        scope.containerChanged(pos, () -> m_155232_(level, pos, state));
        ci.cancel();
    }
}

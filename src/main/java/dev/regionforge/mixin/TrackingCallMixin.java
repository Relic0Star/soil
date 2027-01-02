package dev.regionforge.mixin;

import dev.regionforge.runtime.TrackingWindow;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Existing movement, entity insertion and chunk delivery calls only. A higher
 * priority redirect can own any of these sites without losing vanilla checks.
 */
@Mixin(value = ChunkMap.class, remap = false, priority = 900)
abstract class TrackingCallMixin {
    @Redirect(method = {"m_140184_", "m_140199_", "m_183760_"}, require = 0,
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ChunkMap$TrackedEntity;m_140497_(Lnet/minecraft/server/level/ServerPlayer;)V"))
    private void regionforge$updateViewer(@Coerce Object row, ServerPlayer player) {
        ((TrackingWindow.Row) row).regionforge$update(player);
    }
}

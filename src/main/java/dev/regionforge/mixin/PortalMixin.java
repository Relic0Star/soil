package dev.regionforge.mixin;

import dev.regionforge.runtime.DimensionTicks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = Entity.class, remap = false)
abstract class PortalMixin {
    // Only this vanilla call site discards the result. Do not intercept
    // Entity.changeDimension itself or a third-party ITeleporter.
    @Redirect(method = "m_20157_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;m_5489_(Lnet/minecraft/server/level/ServerLevel;)Lnet/minecraft/world/entity/Entity;"))
    private Entity regionforge$netherPortal(Entity entity, ServerLevel destination) {
        return DimensionTicks.deferPortal(entity, destination) ? null : entity.changeDimension(destination);
    }
}

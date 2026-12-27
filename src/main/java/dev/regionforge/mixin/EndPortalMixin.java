package dev.regionforge.mixin;

import dev.regionforge.runtime.DimensionTicks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.EndPortalBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = EndPortalBlock.class, remap = false)
abstract class EndPortalMixin {
    @Redirect(method = "m_7892_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;m_5489_(Lnet/minecraft/server/level/ServerLevel;)Lnet/minecraft/world/entity/Entity;"))
    private Entity regionforge$endPortal(Entity entity, ServerLevel destination) {
        return DimensionTicks.deferPortal(entity, destination) ? null : entity.changeDimension(destination);
    }
}

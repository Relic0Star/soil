package dev.regionforge.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = Entity.class, remap = false)
public interface EntityStateAccess {
    @Accessor("f_19817_") boolean regionforge$inPortal();
}

package dev.regionforge.mixin;

import net.minecraft.world.entity.item.FallingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = FallingBlockEntity.class, remap = false)
public interface FallingStateAccess {
    @Accessor("f_31939_") boolean regionforge$hurtsEntities();
}

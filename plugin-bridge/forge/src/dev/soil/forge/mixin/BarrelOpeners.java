package dev.soil.forge.mixin;

import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ContainerOpenersCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value=BarrelBlockEntity.class,remap=false)
public interface BarrelOpeners {
    @Accessor("f_155050_") ContainerOpenersCounter soil$barrelOpeners();
}

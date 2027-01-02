package dev.soil.forge.mixin;

import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.ContainerOpenersCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value=ChestBlockEntity.class,remap=false)
public interface ChestOpeners {
    @Accessor("f_155324_") ContainerOpenersCounter soil$chestOpeners();
}

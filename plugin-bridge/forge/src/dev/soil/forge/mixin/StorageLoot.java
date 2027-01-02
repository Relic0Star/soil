package dev.soil.forge.mixin;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Checking the pending table must not generate loot or serialize an inventory. */
@Mixin(value=RandomizableContainerBlockEntity.class,remap=false)
public interface StorageLoot {
    @Accessor("f_59605_") ResourceLocation soil$pendingLoot();
}

package dev.soil.forge.mixin;

import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Snapshot the actual cooldown without saving an inventory or unpacking loot. */
@Mixin(value=HopperBlockEntity.class,remap=false)
public interface HopperTimer {
    @Accessor("f_59302_") int soil$cooldown();
}

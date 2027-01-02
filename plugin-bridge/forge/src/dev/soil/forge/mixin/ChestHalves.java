package dev.soil.forge.mixin;

import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Container order, not the half a player happened to click, defines the slot numbers. */
@Mixin(value=CompoundContainer.class,remap=false)
public interface ChestHalves {
    @Accessor("f_18910_") Container soil$first();
    @Accessor("f_18911_") Container soil$second();
}

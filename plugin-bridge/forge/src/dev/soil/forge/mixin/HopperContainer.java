package dev.soil.forge.mixin;

import net.minecraft.world.Container;
import net.minecraft.world.inventory.HopperMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value=HopperMenu.class,remap=false)
public interface HopperContainer {
    @Accessor("f_39638_") Container soil$hopper();
}

package dev.soil.forge.mixin;

import net.minecraft.world.Container;
import net.minecraft.world.inventory.DispenserMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value=DispenserMenu.class,remap=false)
public interface DispenserContainer {
    @Accessor("f_39431_") Container soil$dispenser();
}

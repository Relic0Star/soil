package dev.soil.forge.mixin;

import net.minecraft.world.entity.decoration.ArmorStand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value=ArmorStand.class,remap=false)
public interface StandSlots {
    @Accessor("f_31541_") int soil$disabledSlots();
}

package dev.regionforge.mixin;

import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = HopperBlockEntity.class, remap = false)
public interface HopperAccess {
    @Accessor("f_59302_") int regionforge$cooldown();
}

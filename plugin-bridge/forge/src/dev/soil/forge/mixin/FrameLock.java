package dev.soil.forge.mixin;

import net.minecraft.world.entity.decoration.ItemFrame;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value=ItemFrame.class,remap=false)
public interface FrameLock {
    @Accessor("f_31755_") boolean soil$fixed();
}

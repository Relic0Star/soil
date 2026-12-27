package dev.regionforge.mixin;

import net.minecraft.core.NonNullList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = CampfireBlockEntity.class, remap = false)
public interface CampfireAccess {
    @Accessor("f_59042_") NonNullList<ItemStack> regionforge$items();
    @Accessor("f_59043_") int[] regionforge$progress();
    @Accessor("f_59044_") int[] regionforge$times();
}

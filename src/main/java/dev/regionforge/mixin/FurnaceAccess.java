package dev.regionforge.mixin;

import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.Container;
import net.minecraft.world.item.crafting.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = AbstractFurnaceBlockEntity.class, remap = false)
public interface FurnaceAccess {
    @Accessor("f_58316_") int regionforge$lit();
    @Accessor("f_58318_") int regionforge$progress();
    @Accessor("f_58319_") int regionforge$total();
    @Accessor("f_58316_") void regionforge$setLit(int ticks);
    @Accessor("f_58318_") void regionforge$setProgress(int progress);
    @Accessor("f_222691_") RecipeManager.CachedCheck<Container, ? extends AbstractCookingRecipe> regionforge$check();
}

package dev.regionforge.mixin;

import net.minecraft.util.random.WeightedRandomList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value=WeightedRandomList.class,remap=false)
public interface SpawnWeightAccess {
    @Accessor("f_146324_") int regionforge$totalWeight();
}

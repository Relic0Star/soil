package dev.regionforge.mixin;

import net.minecraft.world.entity.MobCategory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(targets="net.minecraft.world.level.LocalMobCapCalculator$MobCounts",remap=false)
public interface MobCountAccess {
    @Invoker("m_186522_") boolean regionforge$canSpawn(MobCategory category);
}

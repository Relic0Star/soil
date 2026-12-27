package dev.regionforge.mixin;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.function.Predicate;

@Mixin(value = TargetingConditions.class, remap = false)
public interface GoalAccess {
    @Accessor("f_26873_") double regionforge$range();
    @Accessor("f_26879_") Predicate<LivingEntity> regionforge$selector();
}

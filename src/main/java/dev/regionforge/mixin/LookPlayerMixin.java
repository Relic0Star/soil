package dev.regionforge.mixin;

import dev.regionforge.runtime.PlayerQueries;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=LookAtPlayerGoal.class,remap=false)
abstract class LookPlayerMixin {
    @Redirect(method="m_8036_",require=0,at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/Level;m_45949_(Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;Lnet/minecraft/world/entity/LivingEntity;DDD)Lnet/minecraft/world/entity/player/Player;"))
    private Player regionforge$nearest(Level world, TargetingConditions test, LivingEntity mob, double x, double y, double z) {
        if (((Object)this).getClass()!=LookAtPlayerGoal.class) return world.getNearestPlayer(test,mob,x,y,z);
        return PlayerQueries.nearest(world,test,mob,x,y,z,false);
    }
}

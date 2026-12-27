package dev.regionforge.mixin;

import dev.regionforge.runtime.PlayerQueries;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.TemptGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=TemptGoal.class,remap=false)
abstract class TemptPlayerMixin {
    @Redirect(method="m_8036_",require=0,at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/Level;m_45946_(Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/entity/player/Player;"))
    private Player regionforge$tempt(Level world, TargetingConditions test, LivingEntity mob) {
        if (((Object)this).getClass()!=TemptGoal.class) return world.getNearestPlayer(test,mob);
        return PlayerQueries.nearest(world,test,mob,mob.getX(),mob.getY(),mob.getZ(),false);
    }
}

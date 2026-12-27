package dev.regionforge.mixin;

import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.entity.schedule.Schedule;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = Brain.class, remap = false)
abstract class BrainScheduleMixin {
    // Villagers in many dimensions share the same Schedule. Its timelines
    // advance a mutable keyframe cursor even on a read.
    @Redirect(method = "m_21862_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/schedule/Schedule;m_38019_(I)Lnet/minecraft/world/entity/schedule/Activity;"))
    private Activity regionforge$schedule(Schedule schedule, int time) {
        synchronized (schedule) { return schedule.getActivityAt(time); }
    }
}

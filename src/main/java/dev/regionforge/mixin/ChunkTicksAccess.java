package dev.regionforge.mixin;

import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.Queue;

@Mixin(value = LevelChunkTicks.class, remap = false)
public interface ChunkTicksAccess<T> {
    @Accessor("f_193163_") Queue<ScheduledTick<T>> regionforge$getQueue();
    @Mutable @Accessor("f_193163_") void regionforge$setQueue(Queue<ScheduledTick<T>> queue);
}

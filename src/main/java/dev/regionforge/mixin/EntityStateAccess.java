package dev.regionforge.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = Entity.class, remap = false)
public interface EntityStateAccess {
    @Accessor("f_19847_") EntityType<?> regionforge$rawType();
    @Accessor("f_19817_") boolean regionforge$inPortal();
    @Accessor("f_146801_") EntityInLevelCallback regionforge$levelCallback();
    @Accessor("f_185933_") ChunkPos regionforge$rawChunkPosition();
    @Accessor("f_19853_") Level regionforge$rawLevel();
    @Invoker("m_20073_") boolean regionforge$fluidTick();
}

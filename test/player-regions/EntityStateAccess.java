package dev.regionforge.mixin;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

public interface EntityStateAccess {
    ChunkPos regionforge$rawChunkPosition();
    Level regionforge$rawLevel();
}

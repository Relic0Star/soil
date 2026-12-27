package dev.regionforge.mixin;

import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = ServerChunkCache.class, remap = false)
public interface ChunkOwnerAccess {
    @Accessor("f_8330_") Thread regionforge$getChunkThread();
    @Mutable @Accessor("f_8330_") void regionforge$setChunkThread(Thread thread);
}

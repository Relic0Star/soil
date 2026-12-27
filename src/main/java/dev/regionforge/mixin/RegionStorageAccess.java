package dev.regionforge.mixin;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import java.io.IOException;

@Mixin(value = RegionFileStorage.class, remap = false)
public interface RegionStorageAccess {
    @Invoker("m_63711_") RegionFile regionforge$openRegion(ChunkPos pos) throws IOException;
}

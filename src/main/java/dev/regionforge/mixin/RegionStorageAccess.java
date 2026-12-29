package dev.regionforge.mixin;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.nio.file.Path;
import java.io.IOException;

@Mixin(value = RegionFileStorage.class, remap = false)
public interface RegionStorageAccess {
    @Accessor("f_63700_") Path regionforge$folder();
    @Accessor("f_63701_") boolean regionforge$sync();
    @Invoker("m_63711_") RegionFile regionforge$openRegion(ChunkPos pos) throws IOException;
}

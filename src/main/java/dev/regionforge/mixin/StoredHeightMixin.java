package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import java.util.EnumSet;
import java.util.Set;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = ChunkSerializer.class, remap = false)
abstract class StoredHeightMixin {
    // read() has already restored the long arrays, including vanilla
    // validation of invalid lengths. The remaining EnumSet contains only
    // absent types. With no types, the original loop still visits each
    // column but cannot create or update any heightmap.
    @Redirect(method="m_188230_", require=0, at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/levelgen/Heightmap;m_64256_(Lnet/minecraft/world/level/chunk/ChunkAccess;Ljava/util/Set;)V"))
    private static void regionforge$primeMissing(ChunkAccess chunk, Set<Heightmap.Types> missing) {
        if (missing instanceof EnumSet<?> && chunk != null
                && (chunk.getClass() == LevelChunk.class || chunk.getClass() == ProtoChunk.class)) {
            var engine = RegionForge.engine();
            if (engine != null && engine.storedHeights()) {
                engine.heights.prime(chunk, missing);
                return;
            }
        }
        Heightmap.primeHeightmaps(chunk, missing);
    }
}

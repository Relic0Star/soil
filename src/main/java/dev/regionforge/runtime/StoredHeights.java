package dev.regionforge.runtime;

import dev.regionforge.core.StartupCheck;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/** One coordinator per engine. Only the deserializing caller touches the
 * supplied chunk. No chunk or height array escapes this call. */
public final class StoredHeights {
    private final StartupCheck airCheck = new StartupCheck();
    private final LongAdder saved = new LongAdder(), air = new LongAdder(), requested = new LongAdder();

    public boolean healthy() { return airCheck.healthy(); }

    public void prime(ChunkAccess chunk, Set<Heightmap.Types> missing) {
        if (missing.isEmpty()) {
            saved.increment();
            return;
        }
        // Only an exact ProtoChunk is eligible. Its getBlockState returns
        // Blocks.AIR for every in-bounds position in a hasOnlyAir section.
        // A LevelChunk can have special lookups (e.g. debug terrain).
        if (chunk.getClass() == ProtoChunk.class && chunk.getHighestFilledSectionIndex() == -1) {
            if (airCheck.ready()) {
                // The original loop creates the maps, skips every air
                // block, and never calls setHeight. Keep existing arrays.
                for (var type : missing) chunk.getOrCreateHeightmapUnprimed(type);
                air.increment();
                return;
            }
            Heightmap.primeHeightmaps(chunk, missing);
            if (airCheck.checkNext()) airCheck.complete(allEmpty(chunk, missing));
            return;
        }
        requested.increment();
        Heightmap.primeHeightmaps(chunk, missing);
    }

    private static boolean allEmpty(ChunkAccess chunk, Set<Heightmap.Types> missing) {
        for (var type : missing) {
            if (!chunk.hasPrimedHeightmap(type)) return false;
            for (long word : chunk.getOrCreateHeightmapUnprimed(type).getRawData()) {
                if (word != 0) return false;
            }
        }
        return true;
    }

    public String status(boolean enabled) {
        return "storedHeights=" + enabled + " heightHealthy=" + healthy()
                + " heightSkips=" + saved.sum() + " heightAirChecked=" + airCheck.checked()
                + " heightAir=" + air.sum() + " heightRequests=" + requested.sum();
    }
}

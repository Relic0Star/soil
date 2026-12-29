package dev.regionforge.runtime;

import dev.regionforge.core.SavePacer;
import dev.regionforge.mixin.SaveMapAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;

/** Owner-only. Re-resolve the visible map on every call, including after a holder map promotion. */
final class WorldSaves implements SavePacer.Source {
    private final ServerLevel level;

    WorldSaves(ServerLevel level) { this.level=level; }

    boolean owns(ServerLevel current) { return current==level; }

    private SaveMapAccess access() { return (SaveMapAccess)level.getChunkSource().chunkMap; }

    @Override public int size() { return access().regionforge$visible().size(); }
    @Override public long[] keys() { return access().regionforge$visible().keySet().toLongArray(); }

    @Override public boolean write(long key) {
        var map=access();
        var holder=map.regionforge$visible().get(key);
        if (holder==null || !holder.wasAccessibleSinceLastSave()) return false;
        var future=holder.getChunkToSave();
        if (!future.isDone() || future.isCompletedExceptionally()) return false;
        var data=future.getNow(null);
        if (!(data instanceof LevelChunk chunk) || chunk.getClass()!=LevelChunk.class
                || chunk.getLevel()!=level || chunk.getPos().toLong()!=key || !chunk.isUnsaved()
                || level.noSave() || map.regionforge$cooldowns().getOrDefault(key,-1L)>System.currentTimeMillis())
            return false;

        // Keep normal POI flushing, serialization, Forge save events and the storage queue.
        // Do not extend the native cooldown or consume accessibility. The checkpoint must
        // still see a subsequent edit, even one made on the next tick.
        boolean queued=false;
        try {
            queued=map.regionforge$save(chunk);
            if (!queued) throw new IllegalStateException("Native save declined a dirty full chunk");
            return true;
        } finally {
            if (!queued) chunk.setUnsaved(true);
        }
    }
}

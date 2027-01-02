package net.minecraft.server.level;

import java.util.UUID;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;

public final class ServerLevel extends Level {
    public static final class Source {
        private final LevelChunk chunk = new LevelChunk();
        public Runnable onLookup;

        public LevelChunk getChunkNow(int x, int z) {
            var callback = onLookup;
            onLookup = null;
            if (callback != null) callback.run();
            return x == 0 && z == 0 ? chunk : null;
        }
    }

    private final Source source = new Source();
    public Source getChunkSource() { return source; }
    public ServerPlayer registered;
    public int entityLookups;

    public ServerPlayer getEntity(UUID id) {
        if (registered == null) throw new AssertionError("unexpected respawn");
        entityLookups++;
        return registered.getUUID().equals(id) ? registered : null;
    }
}

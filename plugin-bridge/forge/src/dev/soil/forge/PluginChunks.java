package dev.soil.forge;

import dev.soil.contract.ChunkRequests;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.LoggerFactory;

/** Transient per-server tickets. No persistent /forceload entries or blocking chunk futures. */
final class PluginChunks {
    private static final TicketType<ChunkPos> TYPE=TicketType.create("soil_plugin_load",
            Comparator.comparingLong((ChunkPos p)->p.toLong()),ChunkRequests.TICKET_TIMEOUT);
    private record Target(ServerLevel level,ChunkPos pos,boolean travel) {
        int radius() { return travel ? 2 : 0; }
    }
    private final ChunkRequests<Target> requests;
    PluginChunks(MinecraftServer server) {
        requests=new ChunkRequests<>(new ChunkRequests.Driver<>() {
            public boolean valid(Target key) {
                return server.getLevel(key.level.dimension())==key.level;
            }
            public boolean ready(Target key) {
                var chunk=key.level.getChunkSource().getChunkNow(key.pos.x,key.pos.z);
                return chunk!=null && (!key.travel || (chunk.getFullStatus()==FullChunkStatus.ENTITY_TICKING
                        && key.level.areEntitiesLoaded(key.pos.toLong())));
            }
            public CompletableFuture<Boolean> stored(Target key) {
                // Read through Forge's storage worker so pending saves are visible.
                // Only compare scalar fields on the IO thread. Partial terrain,
                // missing coordinates and mismatched positions get no ticket.
                var pos=key.pos;
                return key.level.getChunkSource().chunkMap.read(pos).thenApply(found->found.filter(tag->
                        tag.contains("xPos",Tag.TAG_INT) && tag.contains("zPos",Tag.TAG_INT)
                        && tag.getInt("xPos")==pos.x && tag.getInt("zPos")==pos.z
                        && "minecraft:full".equals(tag.getString("Status"))).isPresent());
            }
            public void acquire(Target key) {
                key.level.getChunkSource().addRegionTicket(TYPE,key.pos,key.radius(),key.pos);
            }
            public void release(Target key) {
                key.level.getChunkSource().removeRegionTicket(TYPE,key.pos,key.radius(),key.pos);
            }
            public void failure(Target key,RuntimeException failure) {
                LoggerFactory.getLogger("SoilPlugins").warn("Cannot prepare {} {}",key.level.dimension().location(),key.pos,failure);
            }
        });
    }
    CompletableFuture<Boolean> load(ServerLevel level,int x,int z,boolean generate,boolean travel) {
        if (x < -1875000 || x >= 1875000 || z < -1875000 || z >= 1875000)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Chunk outside the world"));
        return requests.request(new Target(level,new ChunkPos(x,z),travel),generate,travel?ChunkRequests.MAX_HOLD:2);
    }
    void tick() { requests.tick(); }
    void close() { requests.close(); }
    String describe() { return requests.describe(); }
}

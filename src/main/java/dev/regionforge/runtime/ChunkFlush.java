package dev.regionforge.runtime;

import dev.regionforge.RegionForge;
import dev.regionforge.core.FlushGroup;
import dev.regionforge.mixin.PendingStoreAccess;
import dev.regionforge.mixin.RegionStorageAccess;
import net.minecraft.nbt.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Access the region cache only on its I/O mailbox. The mailbox stays in
 * this call until all selected files are idle, so none can be evicted during
 * a batch. Cache hits are promoted and at most 32 of 256 slots are touched.
 * Keep the native compression stream, chunk framing and synchronous file mode.
 */
public final class ChunkFlush {
    private ChunkFlush() {}
    private record Pending(ChunkPos pos,long region,CompoundTag data,CompletableFuture<Void> result) {}

    public static boolean matches(RegionFileStorage storage,Path world) {
        if (storage.getClass()!=RegionFileStorage.class) return false;
        var access=(RegionStorageAccess)(Object)storage;
        var dir=access.regionforge$folder().toAbsolutePath().normalize();
        return access.regionforge$sync() && dir.startsWith(world) && dir.endsWith("region");
    }

    public static boolean drain(RegionFileStorage storage, Map<ChunkPos,?> queue, FlushGroup pool) {
        if (queue.getClass()!=LinkedHashMap.class || queue.size()<2 || !pool.available()) return false;
        var items=new ArrayList<Pending>(FlushGroup.LIMIT);
        var owned=new IdentityHashMap<Object,Boolean>();
        var keys=new HashSet<Long>();
        for (var entry:queue.entrySet()) {
            if (!(entry.getValue() instanceof PendingStoreAccess pending)) break;
            var pos=entry.getKey();
            var data=pending.regionforge$data();
            var reply=pending.regionforge$result();
            // A foreign hashCode can throw halfway through removal. Each write needs its own native reply.
            if (pos==null || pos.getClass()!=ChunkPos.class || reply==null ||
                    reply.getClass()!=CompletableFuture.class || owned.put(reply,true)!=null) return false;
            // Deletes, shared tags and unrecognized formats go through vanilla.
            if (data==null || reply.isDone()
                    || data.getClass()!=CompoundTag.class || owned.put(data,true)!=null
                    || !data.contains("xPos",Tag.TAG_INT) || !data.contains("zPos",Tag.TAG_INT)
                    || data.getInt("xPos")!=pos.x || data.getInt("zPos")!=pos.z
                    || !data.contains("Status",Tag.TAG_STRING)) break;
            long key=ChunkPos.asLong(pos.x>>5,pos.z>>5);
            keys.add(key);
            items.add(new Pending(pos,key,data,reply));
            if (items.size()>=FlushGroup.LIMIT) break;
        }
        if (keys.size()<2) return false;
        var access=(RegionStorageAccess)(Object)storage;
        var files=new HashMap<Long,RegionFile>();
        var jobs=new ArrayList<FlushGroup.Write>(items.size());
        for (var item:items) {
            var handle=files.get(item.region);
            if (handle==null) {
                try { handle=access.regionforge$openRegion(item.pos); }
                catch (IOException | RuntimeException failure) {
                    // No queue entry claimed. Let vanilla handle the exception
                    // for this position with its own retry and logging policy.
                    return false;
                }
                if (handle==null || handle.getClass()!=RegionFile.class || files.containsValue(handle)) return false;
                files.put(item.region,handle);
            }
            var file=handle;
            jobs.add(new FlushGroup.Write(item.region,()->{
                try (var out=file.getChunkDataOutputStream(item.pos)) { NbtIo.write(item.data,out); }
            },error->{
                if (error==null) item.result.complete(null);
                else {
                    item.result.completeExceptionally(error);
                    RegionForge.LOG.error("Failed to store chunk {}",item.pos,error);
                }
            }));
        }
        return pool.run(jobs,()->{
            for (var item:items) queue.remove(item.pos);
        });
    }
}

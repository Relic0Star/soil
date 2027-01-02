package dev.regionforge.runtime;

import dev.regionforge.RegionForge;
import dev.regionforge.core.DecodePool;
import dev.regionforge.mixin.RegionStorageAccess;
import net.minecraft.nbt.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import java.io.*;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Pin and read the compressed payload on the original I/O mailbox. Only
 * decompression and NBT parsing of fully detached memory run on the pool. */
public final class ChunkReads {
    /** Only present when both synchronous read paths still have Forge's original semantics. */
    public interface NativeWorker {}
    public interface NativeStorage {}
    static boolean workerHookReady() { return NativeWorker.class.isAssignableFrom(IOWorker.class); }
    static boolean storageHookReady() { return NativeStorage.class.isAssignableFrom(RegionFileStorage.class); }
    public static boolean hooksReady() { return workerHookReady() && storageHookReady(); }

    private static final ThreadLocal<ChunkReads> OPENING = new ThreadLocal<>();
    private DataInputStream detached;
    private ChunkReads() {}

    public static void mark(DataInputStream stream) {
        var opening = OPENING.get();
        if (opening != null) opening.detached = stream;
    }
    public static CompletableFuture<Optional<CompoundTag>> open(DecodePool pool, RegionFileStorage storage,
                                                                ChunkPos pos, PreparedSections.Decoder prepare) throws IOException {
        var file = ((RegionStorageAccess) (Object) storage).regionforge$openRegion(pos);
        var probe = new ChunkReads();
        var previous = OPENING.get();
        OPENING.set(probe);
        final DataInputStream input;
        try { input = file.getChunkDataInputStream(pos); }
        finally { if (previous == null) OPENING.remove(); else OPENING.set(previous); }
        if (input == null) return CompletableFuture.completedFuture(Optional.empty());
        if (probe.detached != input) return CompletableFuture.completedFuture(read(input));
        return pool.submit(() -> {
            try { return read(input); }
            catch (Exception ex) {
                RegionForge.LOG.warn("Failed to decode chunk {}", pos, ex);
                throw ex;
            }
        },prepare);
    }
    private static Optional<CompoundTag> read(DataInputStream input) throws IOException {
        try (input) { return Optional.ofNullable(NbtIo.read(input)); }
    }
}

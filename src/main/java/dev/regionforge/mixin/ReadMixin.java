package dev.regionforge.mixin;

import com.mojang.datafixers.util.Either;
import dev.regionforge.RegionForge;
import dev.regionforge.runtime.ChunkReads;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

@Mixin(value = IOWorker.class, remap = false)
abstract class ReadMixin {
    @Shadow @Final private RegionFileStorage f_63518_; // storage
    @Shadow @Final private Map<ChunkPos, ?> f_63519_; // pendingWrites
    @Shadow private <T> CompletableFuture<T> m_63545_(Supplier<Either<T, Exception>> task) { throw new AssertionError(); }

    @Redirect(method = "m_156587_", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/chunk/storage/IOWorker;m_63545_(Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;"),
            require = 0)
    private CompletableFuture<Optional<CompoundTag>> regionforge$read(IOWorker worker,
            Supplier<Either<Optional<CompoundTag>, Exception>> original, ChunkPos pos) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.parallelReads() || worker.getClass() != IOWorker.class) return m_63545_(original);
        // submitTask preserves vanilla mailbox ordering with saves and deletes.
        // A pending write is more recent than any bytes already stored on disk.
        return this.<CompletableFuture<Optional<CompoundTag>>>m_63545_(() -> {
            if (!engine.parallelReads() || f_63519_.containsKey(pos))
                return original.get().mapLeft(CompletableFuture::completedFuture);
            try {
                var prepare = engine.prepareCounts() ? engine.preparedSections.decoder() : null;
                return Either.left(ChunkReads.open(engine.decoders, f_63518_, pos, prepare));
            }
            catch (Exception e) {
                RegionForge.LOG.warn("Failed to read chunk {}", pos, e);
                return Either.right(e);
            }
        }).thenCompose(future -> future);
    }
}

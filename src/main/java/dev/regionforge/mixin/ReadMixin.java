package dev.regionforge.mixin;

import com.mojang.datafixers.util.Either;
import dev.regionforge.RegionForge;
import dev.regionforge.runtime.ChunkReads;
import dev.regionforge.core.RegionReadGuard;
import dev.regionforge.runtime.ChunkFlush;
import dev.regionforge.runtime.Engine;
import dev.regionforge.core.FlushGroup;
import org.spongepowered.asm.mixin.injection.callback.*;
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

    // Only a native durable synchronization initiated by the server owner
    // may use a batch. Its original future and final storage flush are kept.
    @Unique private final java.util.concurrent.atomic.AtomicInteger regionforge$flushes =
            new java.util.concurrent.atomic.AtomicInteger();
    @Unique private volatile FlushGroup regionforge$origin;
    @Unique private final java.util.concurrent.atomic.AtomicReference<Engine.FinalWrites> regionforge$finalSave =
            new java.util.concurrent.atomic.AtomicReference<>();

    @Inject(method="m_182498_",at=@At("RETURN"),require=0)
    private void regionforge$watchFlush(boolean durable,CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        if (!durable || ((Object)this).getClass()!=IOWorker.class || cir.getReturnValue().isDone()) return;
        var engine=RegionForge.engine();
        if (engine==null) {
            var writes=RegionForge.finalWrites();
            var slot=regionforge$finalSave;
            if (writes!=null && (regionforge$origin==null || regionforge$origin==writes.pool())
                    && writes.accepts(f_63518_) && slot.compareAndSet(null,writes))
                cir.getReturnValue().whenComplete((ignored,error)->slot.compareAndSet(writes,null));
            return;
        }
        if (!engine.acceptsFlush(f_63518_)) return;
        // A late completion on an old mailbox cannot authorize a new server's pool.
        if (regionforge$origin==null) regionforge$origin=engine.writers;
        if (regionforge$origin!=engine.writers) return;
        var counter=regionforge$flushes;
        counter.incrementAndGet();
        cir.getReturnValue().whenComplete((ignored,error)->counter.decrementAndGet());
    }

    @Shadow private void m_63561_() { throw new AssertionError(); }

    @Inject(method="m_63553_",at=@At("HEAD"),require=0,cancellable=true)
    private void regionforge$storePrefix(CallbackInfo ci) {
        var writes=regionforge$finalSave.get();
        if (writes!=null) {
            if (writes!=RegionForge.finalWrites() || !ChunkFlush.drain(f_63518_,f_63519_,writes.pool())) return;
        } else {
            if (regionforge$flushes.get()==0) return;
            var engine=RegionForge.engine();
            if (engine==null || engine.writers!=regionforge$origin || !engine.parallelFlush()
                    || !ChunkFlush.drain(f_63518_,f_63519_,engine.writers)) return;
        }
        // Exactly one successor, using the original mailbox priority.
        m_63561_();
        ci.cancel();
    }

    @Redirect(method = "m_156587_", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/chunk/storage/IOWorker;m_63545_(Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;"),
            require = 0)
    private CompletableFuture<Optional<CompoundTag>> regionforge$read(IOWorker worker,
            Supplier<Either<Optional<CompoundTag>, Exception>> original, ChunkPos pos) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.parallelReads() || worker.getClass() != IOWorker.class
                || pos == null || pos.getClass() != ChunkPos.class || !RegionReadGuard.nativeMap(f_63519_))
            return m_63545_(original);
        // submitTask preserves vanilla mailbox ordering with saves and deletes.
        // A pending write is more recent than any bytes already stored on disk.
        return this.<CompletableFuture<Optional<CompoundTag>>>m_63545_(() -> {
            // Recheck after submission. An alternate mapping may attach
            // semantics to get() that a containsKey() probe would bypass.
            if (!engine.parallelReads() || !RegionReadGuard.nativeMap(f_63519_) || f_63519_.containsKey(pos))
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

package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.RegionForge;
import dev.regionforge.runtime.DimensionTicks;
import dev.regionforge.runtime.LivePhase;
import dev.regionforge.runtime.MachineBatch;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ServerChunkCache.class, remap = false)
abstract class ChunkGuardMixin {
    @Shadow private ChunkHolder m_8364_(long key) { throw new AssertionError(); }

    // Observe only a successful vanilla radius-one post-teleport ticket.
    // A private ticket uses a separate type, so it never re-enters this path.
    @Inject(method="m_8387_", at=@At("RETURN"), require=0)
    private <T> void regionforge$postTeleport(TicketType<T> kind, ChunkPos at, int radius, T argument, CallbackInfo ci) {
        if (kind!=TicketType.POST_TELEPORT || radius!=1 || !(argument instanceof Integer)
                || ((Object)this).getClass()!=ServerChunkCache.class) return;
        var engine=RegionForge.engine();
        if (engine!=null) engine.observeArrival(((ServerChunkCache)(Object)this).level,at);
    }

    @Unique private LevelChunk regionforge$loaded(LivePhase.Scope scope, int x, int z) {
        // The visible map cannot change while this worker holds its read lease.
        // Do not use the owner's mutable four-entry cache from a worker.
        long key = ChunkPos.asLong(x, z);
        LevelChunk cached = scope.cachedChunk(key);
        if (cached != null) return cached;
        var holder = m_8364_(key);
        if (holder == null) return null;
        var found = holder.getFutureIfPresent(ChunkStatus.FULL).getNow(null);
        return found != null && found.left().orElse(null) instanceof LevelChunk chunk
                ? scope.rememberChunk(key, chunk) : null;
    }

    @Inject(method = "m_7131_", at = @At("HEAD"), cancellable = true)
    private void regionforge$now(int x, int z, CallbackInfoReturnable<LevelChunk> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        scope.check(((ServerChunkCache) (Object) this).level);
        cir.setReturnValue(regionforge$loaded(scope, x, z));
    }

    @Inject(method = "m_7587_", at = @At("HEAD"), cancellable = true)
    private void regionforge$checkOwner(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
        var scope = LivePhase.scope();
        if (scope != null) {
            var cache = (ServerChunkCache) (Object) this;
            scope.check(cache.level);
            var chunk = status == ChunkStatus.FULL ? regionforge$loaded(scope, x, z) : null;
            if (chunk != null) cir.setReturnValue(chunk);
            else cir.setReturnValue(scope.call(CHUNK_LOOKUP, () -> cache.getChunk(x, z, status, load)));
            return;
        }
        if (MachineBatch.forbiddenChunkLookup()) throw new IllegalStateException(
                "RegionForge: a local block entity tick tried to load a chunk. Set machine-ticks=false before restarting.");
        if (DimensionTicks.isParallel()) DimensionTicks.checkAccess((ServerChunkCache) (Object) this, x, z);
    }
}

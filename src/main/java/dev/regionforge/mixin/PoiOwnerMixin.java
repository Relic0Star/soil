package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import dev.regionforge.runtime.VillageDistances;
import net.minecraft.core.*;
import net.minecraft.world.entity.ai.village.poi.*;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Optional;
import java.util.function.*;
import java.util.stream.Stream;

/**
 * POI storage can synchronously load whole columns and maintain ticket and
 * distance indices. A stream returned by getInSquare/getInChunk is lazy.
 * Materialize it on the owner before the worker continues its own path search.
 */
@Mixin(value = PoiManager.class, remap = false)
@SuppressWarnings("deprecation") // Intercept the exact 1.20.1 ticket-count method used by vanilla.
abstract class PoiOwnerMixin implements VillageDistances.Source {
    @Unique private volatile VillageDistances regionforge$distances;

    @Override public void regionforge$attachDistances(VillageDistances graph) {
        regionforge$distances = graph;
    }
    @Unique private volatile long regionforge$distanceVersion;

    // Vanilla's DistanceTracker has exactly two input paths. Both the ticket
    // changes and newly loaded sections must invalidate earlier lookups.
    @Inject(method = {"m_5838_", "m_5839_"}, at = @At("HEAD"))
    private void regionforge$changed(long section, CallbackInfo ci) {
        regionforge$distanceVersion++;
    }

    @Inject(method = "m_27166_", at = @At("HEAD"), cancellable = true)
    private void regionforge$square(Predicate<Holder<PoiType>> types, BlockPos pos, int radius,
            PoiManager.Occupancy occupancy, CallbackInfoReturnable<Stream<PoiRecord>> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        PoiManager manager = (PoiManager) (Object) this;
        scope.checkPoi(manager);
        cir.setReturnValue(scope.call(POI_QUERY, () -> manager.getInSquare(types, pos, radius, occupancy).toList()).stream());
    }

    @Inject(method = "m_27117_", at = @At("HEAD"), cancellable = true)
    private void regionforge$chunk(Predicate<Holder<PoiType>> types, ChunkPos chunk,
            PoiManager.Occupancy occupancy, CallbackInfoReturnable<Stream<PoiRecord>> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        PoiManager manager = (PoiManager) (Object) this;
        scope.checkPoi(manager);
        cir.setReturnValue(scope.call(POI_QUERY, () -> manager.getInChunk(types, chunk, occupancy).toList()).stream());
    }

    @Inject(method = "m_217946_", at = @At("HEAD"), cancellable = true)
    private void regionforge$take(Predicate<Holder<PoiType>> types, BiPredicate<Holder<PoiType>,BlockPos> filter,
            BlockPos center, int radius, CallbackInfoReturnable<Optional<BlockPos>> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        PoiManager manager = (PoiManager) (Object) this;
        scope.checkPoi(manager);
        cir.setReturnValue(scope.call(POI_CLAIM, () -> manager.take(types, filter, center, radius)));
    }

    @Inject(method = "m_27154_", at = @At("HEAD"), cancellable = true)
    private void regionforge$release(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        PoiManager manager = (PoiManager) (Object) this;
        scope.checkPoi(manager);
        cir.setReturnValue(scope.call(POI_RELEASE, () -> manager.release(pos)));
    }

    @Inject(method = "m_27091_", at = @At("HEAD"), cancellable = true)
    private void regionforge$exists(BlockPos pos, Predicate<Holder<PoiType>> types, CallbackInfoReturnable<Boolean> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        PoiManager manager = (PoiManager) (Object) this;
        scope.checkPoi(manager);
        cir.setReturnValue(scope.call(POI_QUERY, () -> manager.exists(pos, types)));
    }

    @Inject(method = "m_27177_", at = @At("HEAD"), cancellable = true)
    private void regionforge$type(BlockPos pos, CallbackInfoReturnable<Optional<Holder<PoiType>>> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        PoiManager manager = (PoiManager) (Object) this;
        scope.checkPoi(manager);
        cir.setReturnValue(scope.call(POI_QUERY, () -> manager.getType(pos)));
    }

    @Inject(method = "m_148653_", at = @At("HEAD"), cancellable = true)
    private void regionforge$free(BlockPos pos, CallbackInfoReturnable<Integer> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        PoiManager manager = (PoiManager) (Object) this;
        scope.checkPoi(manager);
        cir.setReturnValue(scope.call(POI_QUERY, () -> manager.getFreeTickets(pos)));
    }

    @Inject(method = "m_27098_", at = @At("HEAD"), cancellable = true)
    private void regionforge$distance(SectionPos pos, CallbackInfoReturnable<Integer> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        PoiManager manager = (PoiManager) (Object) this;
        cir.setReturnValue(scope.distance(manager, pos, regionforge$distanceVersion, regionforge$distances));
    }
}

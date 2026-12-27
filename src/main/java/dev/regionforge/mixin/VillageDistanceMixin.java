package dev.regionforge.mixin;

import dev.regionforge.runtime.VillageDistances;
import net.minecraft.server.level.SectionTracker;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * In 1.20.1 sectionsToVillage drains pending edges, then reads getLevel.
 * A drained graph needs only that exact read. LivePhase keeps the world
 * owner and all synchronous POI mutations excluded throughout the query.
 */
@Mixin(targets = "net.minecraft.world.entity.ai.village.poi.PoiManager$DistanceTracker", remap = false)
abstract class VillageDistanceMixin extends SectionTracker implements VillageDistances {
    private VillageDistanceMixin(int levels, int queued, int expected) { super(levels, queued, expected); }

    @Shadow protected abstract int m_6172_(long section);

    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void regionforge$bind(PoiManager manager, CallbackInfo ci) {
        ((VillageDistances.Source) manager).regionforge$attachDistances(this);
    }

    @Override public int regionforge$readSettled(long section) {
        return hasWork() ? VillageDistances.PENDING : m_6172_(section);
    }
}

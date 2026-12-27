package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.SectionOrder;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.core.SectionPos;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * For very small queries, use the level's current section map without
 * enumerating unrelated sections in an X column. Never retain a section,
 * an entity list or an accessibility decision after the current lookup.
 */
@Mixin(value = EntitySectionStorage.class, remap = false)
abstract class SectionQueryMixin<T extends EntityAccess> {
    @Shadow @Final private Long2ObjectMap<EntitySection<T>> f_156852_;

    @Inject(method = "m_188362_", at = @At("HEAD"), cancellable = true, require = 0)
    private void regionforge$smallBox(AABB box, AbortableIterationConsumer<EntitySection<T>> visitor, CallbackInfo ci) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.sectionQueries() || ((Object)this).getClass()!=EntitySectionStorage.class) return;
        if (!(box.minX <= box.maxX && box.minZ <= box.maxZ && box.minY <= box.maxY)
                || box.minX < -30_000_000 || box.maxX > 30_000_000 || box.minZ < -30_000_000 || box.maxZ > 30_000_000
                || box.minY < -500_000 || box.maxY > 500_000) return;
        int x0=SectionPos.posToSectionCoord(box.minX - 2), x1=SectionPos.posToSectionCoord(box.maxX + 2);
        int y0=SectionPos.posToSectionCoord(box.minY - 4), y1=SectionPos.posToSectionCoord(box.maxY);
        int z0=SectionPos.posToSectionCoord(box.minZ - 2), z1=SectionPos.posToSectionCoord(box.maxZ + 2);
        if (!SectionOrder.small(x0,y0,z0,x1,y1,z1)) return;
        engine.sectionQuery();
        ci.cancel();
        for (int x=x0;x<=x1;x++) {
            for (int iz=0;iz<=z1-z0;iz++) {
                int z=SectionOrder.coordinate(z0,z1,iz);
                for (int iy=0;iy<=y1-y0;iy++) {
                    int y=SectionOrder.coordinate(y0,y1,iy);
                    var section=f_156852_.get(SectionPos.asLong(x,y,z));
                    if (section!=null && !section.isEmpty() && section.getStatus().isAccessible()
                            && visitor.accept(section).shouldAbort()) return;
                }
            }
        }
    }
}

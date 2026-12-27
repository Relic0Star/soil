package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.DataIndex;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.network.syncher.SynchedEntityData.DataItem;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.concurrent.locks.*;

/**
 * Only short-circuit SynchedEntityData.get, never set, define, dirty-data
 * packing or assignment. Every indexed entry is the original DataItem.
 * No entry is copied between entities or reused across reconnections.
 */
@Mixin(value = SynchedEntityData.class, remap = false)
abstract class EntityDataMixin {
    @Shadow @Final private ReadWriteLock f_135346_;
    @Unique private volatile DataIndex<DataItem<?>> regionforge$entries;

    @Inject(method = "m_135379_", at = @At("RETURN"))
    private <T> void regionforge$remember(EntityDataAccessor<T> key, CallbackInfoReturnable<DataItem<T>> result) {
        var value = result.getReturnValue();
        if (value == null || value.getAccessor() != key || !(f_135346_ instanceof ReentrantReadWriteLock lock)) return;
        var engine = RegionForge.engine();
        if (engine == null || !engine.dataIndexPolicy()) return;
        var entries = regionforge$entries;
        // Two concurrent first readers may each warm a new table. Losing a
        // warm slot is harmless; both see the same original entry on a miss.
        if (entries == null) regionforge$entries = entries = new DataIndex<>(lock);
        if (entries.remember(key.getId(), value)) engine.indexedEntry();
    }

    @Inject(method = "m_135370_", at = @At("HEAD"), cancellable = true)
    @SuppressWarnings("unchecked")
    private <T> void regionforge$read(EntityDataAccessor<T> key, CallbackInfoReturnable<T> result) {
        var entries = regionforge$entries;
        if (entries == null || key == null) return;
        var engine = RegionForge.engine();
        if (engine == null || !engine.dataIndexPolicy()) return;
        var item = entries.lookup(key.getId());
        if (item != null && item.getAccessor() == key) result.setReturnValue((T) item.getValue());
    }
}

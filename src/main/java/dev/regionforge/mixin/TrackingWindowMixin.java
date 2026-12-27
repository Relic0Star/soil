package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.TrackingFrame;
import dev.regionforge.runtime.TrackingWindow;
import it.unimi.dsi.fastutil.objects.ObjectCollection;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Filter only the existing movement visitor. Never create, remove or reorder pairings here. */
@Mixin(value=ChunkMap.class, remap=false)
abstract class TrackingWindowMixin implements TrackingWindow.Owner {
    @Unique private TrackingFrame regionforge$frame;
    @Unique private int regionforge$editing;

    @Unique private void regionforge$discard() {
        if (regionforge$frame != null) {
            regionforge$frame.validity().invalidate();
            regionforge$frame = null;
        }
    }

    @Inject(method={"m_140199_","m_140331_"},at=@At("HEAD"))
    private void regionforge$beforeEdit(Entity entity, CallbackInfo ci) {
        regionforge$editing++;
        regionforge$discard();
    }
    @Inject(method={"m_140199_","m_140331_"},at=@At("RETURN"))
    private void regionforge$afterEdit(Entity entity, CallbackInfo ci) {
        regionforge$discard();
        regionforge$editing--;
    }

    @Override public void regionforge$pair(int slot, Object tracker, Object connection) {
        if (regionforge$frame != null) regionforge$frame.pair(slot,tracker,connection);
    }

    @Redirect(method="m_140184_", require=0, at=@At(value="INVOKE", ordinal=0,
            target="Lit/unimi/dsi/fastutil/objects/ObjectCollection;iterator()Lit/unimi/dsi/fastutil/objects/ObjectIterator;"))
    private ObjectIterator<?> regionforge$candidates(ObjectCollection<?> all, ServerPlayer player) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.trackingWindow() || regionforge$editing != 0
                || all.size() < 64 || player.connection == null) {
            regionforge$discard();
            return all.iterator();
        }
        var frame = regionforge$frame;
        if (frame == null || !frame.validity().valid() || frame.size() != all.size()) {
            regionforge$discard();
            frame = new TrackingFrame(all.size());
            for (var tracker : all) ((TrackingWindow.Row) tracker).regionforge$append(frame);
            regionforge$frame = frame;
            engine.trackingBuild();
        }
        var p = player.position();
        double limit = ((TrackingMapAccess)(Object)this).regionforge$trackingView()*16.0;
        return TrackingWindow.iterate(engine,frame.select(p.x,p.z,limit,player.connection));
    }
}

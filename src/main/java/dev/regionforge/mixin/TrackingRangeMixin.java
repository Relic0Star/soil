package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import java.util.Collections;
import java.util.Set;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.server.network.ServerPlayerConnection;
import dev.regionforge.core.TrackingFrame;
import dev.regionforge.runtime.TrackingWindow;

/**
 * ChunkMap checks the tracking range once per entity and moving player.
 * The vanilla indirect-passenger walk builds a stream even for empty lists.
 * Only bypass that walk here, where the result is consumed synchronously.
 * The vanilla range, visibility, updates to seenBy and packets are unchanged.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity", remap = false)
abstract class TrackingRangeMixin implements TrackingWindow.Row {
    @Shadow @Final private ChunkMap f_140470_;
    @Shadow @Final private Entity f_140472_;
    @Shadow public abstract void m_140485_(ServerPlayer player);

    @Shadow @Final private Set<ServerPlayerConnection> f_140475_;
    @Unique private int regionforge$slot = -1;
    // All bits start set, so no unpair can be skipped before the first
    // complete scan. Never subtract on removal. A collision or stale bit
    // merely delegates to vanilla until the next scan rebuilds the mask.
    @Unique private long regionforge$viewers = -1L;

    @Override public void regionforge$append(TrackingFrame frame) {
        var pos = f_140472_.position();
        boolean dynamic = f_140472_ instanceof ServerPlayer;
        long seen = 0;
        for (var connection : f_140475_) seen |= TrackingFrame.mask(connection);
        regionforge$viewers = seen;
        if (!dynamic) {
            ((TrackingWindow.Positioned) f_140472_).regionforge$watch(frame.validity(),pos.x,pos.z);
        }
        regionforge$slot = frame.append(this,pos.x,pos.z,dynamic,seen);
    }

    // seenBy.add has just returned true. Remember all new pairs, also in
    // safe/off mode, so a range exit can always reach vanilla removePlayer.
    @Inject(method="m_140497_", at=@At(value="INVOKE",
            target="Lnet/minecraft/server/level/ServerEntity;m_8541_(Lnet/minecraft/server/level/ServerPlayer;)V"))
    private void regionforge$pair(ServerPlayer player, CallbackInfo ci) {
        if (regionforge$slot >= 0) {
            regionforge$viewers |= TrackingFrame.mask(player.connection);
            ((TrackingWindow.Owner) f_140470_).regionforge$pair(regionforge$slot,this,player.connection);
        }
    }

    // Vanilla caps the effective tracking radius (including all passengers)
    // at this ChunkMap's actual view distance. Preserve the unpairing path:
    // a player may just have moved out of view, including on teleports.
    @Inject(method = "m_140497_", at = @At("HEAD"), cancellable = true, require = 0)
    private void regionforge$outsideView(ServerPlayer player, CallbackInfo ci) {
        if (player == f_140472_) return;
        var engine = RegionForge.engine();
        if (engine == null || !engine.trackingPolicy()) return;
        double limit = ((TrackingMapAccess) f_140470_).regionforge$trackingView() * 16.0;
        var p = player.position();
        var t = f_140472_.position();
        double dx = p.x - t.x, dz = p.z - t.z;
        if (limit > 0.0 && dx * dx + dz * dz > limit * limit) {
            if (regionforge$viewers == -1L || player.connection == null
                    || TrackingFrame.mightSee(regionforge$viewers, player.connection))
                m_140485_(player);
            else engine.trackingAbsent();
            ci.cancel();
        }
    }

    @Redirect(method = "m_140496_", require = 0,
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/Entity;m_146897_()Ljava/lang/Iterable;"))
    private Iterable<Entity> regionforge$trackingPassengers(Entity entity) {
        var engine = RegionForge.engine();
        if (engine != null && engine.trackingPolicy()) {
            if (!entity.isVehicle()) {
                engine.trackingEmpty();
                return Collections.emptyList();
            }
            engine.trackingMounted();
        }
        return entity.getIndirectPassengers();
    }
}

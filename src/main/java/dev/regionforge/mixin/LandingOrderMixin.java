package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.LandingOrder;
import dev.regionforge.core.ChunkDelta;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.apache.commons.lang3.mutable.MutableObject;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Pinned to Forge 47.4.32. The third call is only in the destination loop
 * for a move with disjoint views. The vanilla tracker, source unwatch loop,
 * center update, tickets and entity handling have already run. Replace that
 * final loop once, on the level owner, with one vanilla call per offset.
 */
@Mixin(value=ChunkMap.class, remap=false)
abstract class LandingOrderMixin {
    @Shadow protected abstract void m_183754_(ServerPlayer player, ChunkPos chunk,
        MutableObject<ClientboundLevelChunkWithLightPacket> packet, boolean before, boolean after);
    @Unique private LandingOrder regionforge$landing;
    @Unique private ChunkDelta regionforge$delta;
    @Shadow @Final private ServerLevel f_140133_;

    // This point is after tracker movement, spectator state, ticket updates
    // and the cache center packet. Capture the old position from the method:
    // the player may already hold the new section. If locals change, leave
    // the entire original tail intact. Larger moves include teleports.
    @Inject(method="m_140184_", require=0, cancellable=true, locals=LocalCapture.CAPTURE_FAILSOFT,
            at=@At(value="INVOKE", ordinal=0, target="Lnet/minecraft/core/SectionPos;m_123170_()I"))
    private void regionforge$moveView(ServerPlayer player, CallbackInfo ci, int x, int z, SectionPos old) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.watchDelta() || player.getClass() != ServerPlayer.class
                || ((Object)this).getClass() != ChunkMap.class || player.level() != f_140133_
                || Thread.currentThread() != ((LevelOwnerAccess)f_140133_).regionforge$getLevelThread()) return;
        int ox = old.x(), oz = old.z();
        if (Math.abs((long)x-ox) > 1 || Math.abs((long)z-oz) > 1
                || Math.abs((long)ox) > 1_875_000 || Math.abs((long)oz) > 1_875_000) return;
        int view = ((TrackingMapAccess)(Object)this).regionforge$trackingView();
        if (view < 2 || view > 34) return;
        var cache = regionforge$delta;
        if (cache == null || cache.view() != view) {
            cache = new ChunkDelta(view, (dx,dz) -> ChunkMap.isChunkInRange(dx,dz,0,0,view));
            regionforge$delta = cache;
        }
        var change = cache.shift(x-ox,z-oz);
        if (change == null) return;
        for (var offset : change.visits()) {
            m_183754_(player, new ChunkPos(ox+offset.x(),oz+offset.z()),
                    new MutableObject<>(), !offset.entering(), offset.entering());
        }
        engine.recordWatch(change.visits().size(), change.skipped());
        ci.cancel();
    }

    @Inject(method="m_140184_", cancellable=true, require=0, at=@At(value="INVOKE",ordinal=2,
        target="Lnet/minecraft/server/level/ChunkMap;m_183754_(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/ChunkPos;Lorg/apache/commons/lang3/mutable/MutableObject;ZZ)V"))
    private void regionforge$centerFirst(ServerPlayer player, CallbackInfo ci) {
        var engine=RegionForge.engine();
        if(engine==null || !engine.centerFirst() || player.getClass()!=ServerPlayer.class
                || ((Object)this).getClass()!=ChunkMap.class) return;
        int view=((TrackingMapAccess)(Object)this).regionforge$trackingView();
        if(view<2 || view>34) return;
        var center=player.getLastSectionPos();
        int x=center.x(),z=center.z();
        var order=regionforge$landing;
        if(order==null || order.view()!=view) {
            order=new LandingOrder(view,(dx,dz)->ChunkMap.isChunkInRange(dx,dz,0,0,view));
            regionforge$landing=order;
        }
        for(var offset:order.visits()){
            m_183754_(player,new ChunkPos(x+offset.x(),z+offset.z()),new MutableObject<>(),false,true);
        }
        engine.recordTransfer(order.visits().size());
        ci.cancel();
    }
}

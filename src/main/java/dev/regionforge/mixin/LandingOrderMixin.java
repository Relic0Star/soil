package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.LandingOrder;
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

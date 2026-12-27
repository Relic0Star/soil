package dev.regionforge.mixin;

import dev.regionforge.runtime.LivePhase;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = FallingBlockEntity.class, remap = false)
abstract class FallingPacketMixin {
    @Redirect(method = "m_8119_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ChunkMap;m_140201_(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/network/protocol/Packet;)V"))
    private void regionforge$broadcastLanding(ChunkMap map, Entity entity, Packet<?> packet) {
        var scope = LivePhase.scope();
        if (scope == null) map.broadcast(entity, packet);
        else {
            scope.check(entity.level());
            scope.perform(() -> map.broadcast(entity, packet));
        }
    }
}

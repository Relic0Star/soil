package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.ActorTicks;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.DirectionalPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = FallingBlockEntity.class, remap = false, priority = 900)
abstract class FallingPacketMixin {
    // BlockPlaceContext's constructor reads the live target and calls its
    // canBeReplaced. Do not pre-read it or reuse the earlier landing state.
    @Redirect(method = "m_8119_", require = 0, at = @At(value = "NEW", target =
            "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/Direction;)Lnet/minecraft/world/item/context/DirectionalPlaceContext;"))
    private DirectionalPlaceContext regionforge$landingContext(Level world, BlockPos pos, Direction direction,
                                                              ItemStack item, Direction face) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockModSet()) return new DirectionalPlaceContext(world, pos, direction, item, face);
        scope.check(world);
        return scope.call(FALLING_CONTEXT, () -> new DirectionalPlaceContext(world, pos, direction, item, face));
    }

    // Vanilla then asks the state captured before constructing the context.
    // The two calls can have different receivers and different results.
    @Redirect(method = "m_8119_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;m_60629_(Lnet/minecraft/world/item/context/BlockPlaceContext;)Z"))
    private boolean regionforge$landingReplace(BlockState state, BlockPlaceContext context) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockState(state)) return state.canBeReplaced(context);
        scope.check(context.getLevel());
        return scope.call(FALLING_REPLACE, state, () -> state.canBeReplaced(context));
    }

    @Redirect(method = "m_8119_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/FallingBlock;m_53241_(Lnet/minecraft/world/level/block/state/BlockState;)Z"))
    private boolean regionforge$landingSupport(BlockState state) {
        return ActorTicks.freeBelow(state);
    }

    @Redirect(method = "m_8119_", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ChunkMap;m_140201_(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/network/protocol/Packet;)V"))
    private void regionforge$broadcastLanding(ChunkMap map, Entity entity, Packet<?> packet) {
        var scope = LivePhase.scope();
        if (scope == null) map.broadcast(entity, packet);
        else {
            scope.check(entity.level());
            scope.perform(FALLING_BROADCAST, () -> map.broadcast(entity, packet));
        }
    }
}

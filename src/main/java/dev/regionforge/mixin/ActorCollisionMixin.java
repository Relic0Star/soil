package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = BlockCollisions.class, remap = false, priority = 900)
abstract class ActorCollisionMixin {
    // Both the initial obstruction check and the swept movement query use
    // this iterator. Keep its cursor stationary until the owner returns.
    @Redirect(method = "computeNext()Ljava/lang/Object;", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;m_60742_(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;"))
    private VoxelShape regionforge$shape(BlockState state, BlockGetter world, BlockPos pos, CollisionContext context) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockState(state)) return state.getCollisionShape(world, pos, context);
        if (world instanceof Level level) scope.check(level);
        return scope.call(COLLISION_SHAPE, state, () -> state.getCollisionShape(world, pos, context));
    }
}

package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.runtime.CampfireClocks;
import dev.regionforge.runtime.OperationHooks;
import dev.regionforge.core.Compatibility.Feature;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = CampfireBlockEntity.class, remap = false)
abstract class CampfireClockMixin implements CampfireClocks.Attached {
    @Unique private CampfireClocks.Lease regionforge$lease;
    @Override public CampfireClocks.Lease regionforge$fire() { return regionforge$lease; }
    @Override public void regionforge$fire(CampfireClocks.Lease lease) { regionforge$lease = lease; }

    @Inject(method = "m_155306_", at = @At("HEAD"), cancellable = true)
    private static void regionforge$apply(Level level, BlockPos pos, BlockState state,
                                          CampfireBlockEntity fire, CallbackInfo ci) {
        var engine = RegionForge.engine();
        if (engine != null && level instanceof ServerLevel world) {
            if (engine.campfires.consume(world,state,fire,(CampfireClocks.Attached) fire)) ci.cancel();
            else OperationHooks.cooking(engine, world, Feature.CAMPFIRES, fire);
        }
    }

    @Inject(method = "m_155306_", at = @At("RETURN"))
    private static void regionforge$enroll(Level level, BlockPos pos, BlockState state,
                                           CampfireBlockEntity fire, CallbackInfo ci) {
        var engine = RegionForge.engine();
        if (engine != null && level instanceof ServerLevel world)
            engine.campfires.observe(world,state,fire,(CampfireClocks.Attached) fire);
    }
}

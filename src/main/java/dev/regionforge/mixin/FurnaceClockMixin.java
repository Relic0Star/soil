package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.runtime.FurnaceClocks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = AbstractFurnaceBlockEntity.class, remap = false)
abstract class FurnaceClockMixin implements FurnaceClocks.Attached {
    @Unique private FurnaceClocks.Lease regionforge$currentLease;
    @Override public FurnaceClocks.Lease regionforge$lease() { return regionforge$currentLease; }
    @Override public void regionforge$lease(FurnaceClocks.Lease lease) { regionforge$currentLease = lease; }

    @Inject(method = "m_155013_", at = @At("HEAD"), cancellable = true)
    private static void regionforge$poll(Level level, BlockPos pos, BlockState state,
                                         AbstractFurnaceBlockEntity furnace, CallbackInfo ci) {
        var engine = RegionForge.engine();
        if (engine != null && level instanceof ServerLevel world
                && engine.furnaces.consume(world, state, furnace, (FurnaceClocks.Attached) furnace)) ci.cancel();
    }

    @Inject(method = "m_155013_", at = @At("RETURN"))
    private static void regionforge$enroll(Level level, BlockPos pos, BlockState state,
                                           AbstractFurnaceBlockEntity furnace, CallbackInfo ci) {
        var engine = RegionForge.engine();
        if (engine != null && level instanceof ServerLevel world)
            engine.furnaces.observe(world, state, furnace, (FurnaceClocks.Attached) furnace);
    }
}

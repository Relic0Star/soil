package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.runtime.FurnaceClocks;
import dev.regionforge.runtime.OperationHooks;
import dev.regionforge.core.Compatibility.Feature;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = AbstractFurnaceBlockEntity.class, remap = false)
abstract class FurnaceClockMixin implements FurnaceClocks.Attached {
    @Unique private FurnaceClocks.Lease regionforge$currentLease;
    @Unique private AbstractCookingRecipe regionforge$matched;
    @Override public AbstractCookingRecipe regionforge$takeMatch() {
        var result = regionforge$matched;
        regionforge$matched = null;
        return result;
    }
    @Override public FurnaceClocks.Lease regionforge$lease() { return regionforge$currentLease; }
    @Override public void regionforge$lease(FurnaceClocks.Lease lease) { regionforge$currentLease = lease; }

    // The same block entity can be removed and revived between two owner visits.
    @Inject(method = "invalidateCaps()V", at = @At("HEAD"))
    private void regionforge$invalidateClock(CallbackInfo ci) {
        var lease = regionforge$currentLease;
        if (lease != null) lease.abandon();
    }

    @Inject(method = "m_155013_", at = @At("HEAD"), cancellable = true)
    private static void regionforge$poll(Level level, BlockPos pos, BlockState state,
                                         AbstractFurnaceBlockEntity furnace, CallbackInfo ci) {
        ((FurnaceClocks.Attached) furnace).regionforge$takeMatch();
        var engine = RegionForge.engine();
        if (engine != null && level instanceof ServerLevel world) {
            if (engine.furnaces.consume(world, state, furnace, (FurnaceClocks.Attached) furnace)) ci.cancel();
            else OperationHooks.cooking(engine, world, Feature.FURNACES, furnace);
        }
    }

    // Observe Forge's actual canBurn result without redirecting the lookup.
    // A replaced path or a non-cooking recipe never gets a clock lease.
    @Inject(method = "m_155005_", at = @At("RETURN"), require = 0)
    private void regionforge$matched(RegistryAccess access, Recipe<?> recipe, NonNullList<ItemStack> items,
                                      int limit, CallbackInfoReturnable<Boolean> ci) {
        regionforge$matched = ci.getReturnValueZ() && recipe instanceof AbstractCookingRecipe cooking ? cooking : null;
    }

    @Inject(method = "m_155013_", at = @At("RETURN"))
    private static void regionforge$enroll(Level level, BlockPos pos, BlockState state,
                                           AbstractFurnaceBlockEntity furnace, CallbackInfo ci) {
        var holder = (FurnaceClocks.Attached) furnace;
        var match = holder.regionforge$takeMatch();
        var engine = RegionForge.engine();
        if (match != null && engine != null && level instanceof ServerLevel world)
            engine.furnaces.observe(world, state, furnace, holder, match);
    }
}

package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.runtime.RandomTicks;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.GameRules;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ServerChunkCache.class, remap = false)
abstract class RandomBatchMixin implements RandomTicks.Access {
    @Unique private RandomTicks regionforge$selected;

    @Override public RandomTicks regionforge$randomTicks() { return regionforge$selected; }

    @Inject(method = "m_8490_", at = @At("HEAD"))
    private void regionforge$beginSelected(CallbackInfo ci) {
        var world = ((ServerChunkCache) (Object) this).level;
        var engine = RegionForge.engine();
        regionforge$selected = engine != null && engine.canTickRandom(world)
                && world.getGameRules().getInt(GameRules.RULE_RANDOMTICKING) > 0 ? new RandomTicks(engine, world) : null;
    }

    @Inject(method = "m_8490_", at = @At(value = "CONSTANT", args = "stringValue=customSpawners"))
    private void regionforge$beforeSpawners(CallbackInfo ci) { regionforge$finishSelected(); }

    @Inject(method = "m_8490_", at = @At("RETURN"))
    private void regionforge$endSelected(CallbackInfo ci) { regionforge$finishSelected(); }

    @Unique private void regionforge$finishSelected() {
        var selected = regionforge$selected;
        regionforge$selected = null;
        if (selected != null) selected.finish();
    }
}

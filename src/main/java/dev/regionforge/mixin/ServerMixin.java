package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.SaveTimings;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Redirect Forge's level iteration and observe live saves on the server owner. */
@Mixin(value = MinecraftServer.class, remap = false)
abstract class ServerMixin {
    @Shadow private Map<ResourceKey<Level>, long[]> perWorldTickTimes;
    @Shadow private boolean f_129728_; // mayHaveDelayedTasks
    @Shadow private long f_129727_; // delayedTasksMaxNextTickTime
    @Shadow private ServerLevel[] getWorldArray() { throw new AssertionError(); }
    @Shadow private void m_276346_(ServerLevel level) { throw new AssertionError(); }
    @Unique private static final ServerLevel[] REGIONFORGE_EMPTY = new ServerLevel[0];

    @Unique private SaveTimings regionforge$saveTimer() {
        var engine = RegionForge.engine();
        return engine == null ? null : engine.saveTimings((MinecraftServer)(Object)this);
    }

    // saveEverything(suppressLog, flush, force) includes players and chunks.
    // Leave arguments, return value, exceptions and the native save order alone.
    @Inject(method = "m_195514_(ZZZ)Z", at = @At("HEAD"), require = 0)
    private void regionforge$saveStart(boolean quiet, boolean flush, boolean force, CallbackInfoReturnable<Boolean> ci) {
        var timer = regionforge$saveTimer();
        if (timer != null) timer.begin(flush);
    }

    @Inject(method = "m_195514_(ZZZ)Z", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;m_129885_(ZZZ)Z"), require = 0)
    private void regionforge$saveChunks(boolean quiet, boolean flush, boolean force, CallbackInfoReturnable<Boolean> ci) {
        var timer = regionforge$saveTimer();
        if (timer != null) timer.chunks();
    }

    @Inject(method = "m_195514_(ZZZ)Z", at = @At("RETURN"), require = 0)
    private void regionforge$saveEnd(boolean quiet, boolean flush, boolean force, CallbackInfoReturnable<Boolean> ci) {
        var timer = regionforge$saveTimer();
        if (timer != null) timer.end();
    }

    @Redirect(method = "m_5703_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;getWorldArray()[Lnet/minecraft/server/level/ServerLevel;"))
    private ServerLevel[] regionforge$levels(MinecraftServer server, BooleanSupplier haveTime) {
        var levels = getWorldArray();
        var engine = RegionForge.engine();
        if (engine == null || !engine.canTickDimensions(server, levels)) return levels;
        long deadline = f_129728_ ? f_129727_ : server.getNextTickTime();
        engine.dimensions.tick(levels, haveTime, deadline, this::m_276346_, perWorldTickTimes);
        return REGIONFORGE_EMPTY;
    }
}

package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Intercept just Forge's level iteration. Commands, player list, packets,
 * autosaves and the tick lifecycle remain on the unmodified server thread. */
@Mixin(value = MinecraftServer.class, remap = false)
abstract class ServerMixin {
    @Shadow private Map<ResourceKey<Level>, long[]> perWorldTickTimes;
    @Shadow private boolean f_129728_; // mayHaveDelayedTasks
    @Shadow private long f_129727_; // delayedTasksMaxNextTickTime
    @Shadow private ServerLevel[] getWorldArray() { throw new AssertionError(); }
    @Shadow private void m_276346_(ServerLevel level) { throw new AssertionError(); }
    @Unique private static final ServerLevel[] REGIONFORGE_EMPTY = new ServerLevel[0];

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

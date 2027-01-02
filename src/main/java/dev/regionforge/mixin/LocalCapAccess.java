package dev.regionforge.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.LocalMobCapCalculator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;
import java.util.Map;

/** Owned by the current natural-spawn pass, never shared across ticks. */
@Mixin(value=LocalMobCapCalculator.class,remap=false)
public interface LocalCapAccess {
    @Accessor("f_186499_") ChunkMap regionforge$capSource();
    @Accessor("f_186497_") Long2ObjectMap<List<ServerPlayer>> regionforge$nearbyPlayers();
    @Accessor("f_186498_") Map<ServerPlayer,Object> regionforge$liveCounts();
}

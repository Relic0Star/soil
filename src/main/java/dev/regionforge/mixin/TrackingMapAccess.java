package dev.regionforge.mixin;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = ChunkMap.class, remap = false)
public interface TrackingMapAccess {
    @Accessor("f_140133_") ServerLevel regionforge$trackingLevel();
    @Accessor("f_140126_") int regionforge$trackingView();
}

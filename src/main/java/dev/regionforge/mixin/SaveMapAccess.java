package dev.regionforge.mixin;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value=ChunkMap.class, remap=false)
public interface SaveMapAccess {
    @Accessor("f_140130_") Long2ObjectLinkedOpenHashMap<ChunkHolder> regionforge$visible();
    @Accessor("f_202981_") Long2LongMap regionforge$cooldowns();
    @Invoker("m_140258_") boolean regionforge$save(ChunkAccess chunk);
}

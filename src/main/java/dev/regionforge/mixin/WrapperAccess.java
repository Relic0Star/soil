package dev.regionforge.mixin;

import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$RebindableTickingBlockEntityWrapper", remap = false)
public interface WrapperAccess {
    @Accessor("f_156444_") TickingBlockEntity regionforge$delegate();
}

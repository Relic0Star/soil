package dev.soil.readcompat.mixin;

import dev.soil.readcompat.ReadCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Unrelated storage injection. The control must still use detached reads. */
@Mixin(value = RegionFileStorage.class, remap = false, priority = 1200)
abstract class WriteWitness {
    @Inject(method = "m_63708_(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/nbt/CompoundTag;)V",
            at = @At("RETURN"), require = 1)
    private void soilreadcompat$write(ChunkPos pos, CompoundTag tag, CallbackInfo ci) {
        ReadCompat.write(pos);
    }
}

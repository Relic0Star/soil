package dev.soil.readcompat.mixin;

import dev.soil.readcompat.ReadCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = RegionFileStorage.class, remap = false, priority = 1200)
abstract class StorageHook {
    @Inject(method = "m_63706_(Lnet/minecraft/world/level/ChunkPos;)Lnet/minecraft/nbt/CompoundTag;",
            at = @At("RETURN"), require = 1)
    private void soilreadcompat$storage(ChunkPos pos, CallbackInfoReturnable<CompoundTag> cir) {
        ReadCompat.change("storage", pos, cir.getReturnValue());
    }
}

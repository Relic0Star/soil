package dev.soil.readcompat.mixin;

import com.mojang.datafixers.util.Either;
import dev.soil.readcompat.ReadCompat;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = IOWorker.class, remap = false, priority = 1200)
abstract class SupplierHook {
    @Inject(method = "m_223494_(Lnet/minecraft/world/level/ChunkPos;)Lcom/mojang/datafixers/util/Either;",
            at = @At("RETURN"), require = 1)
    private void soilreadcompat$supplier(ChunkPos pos, CallbackInfoReturnable<Either<Optional<CompoundTag>, Exception>> cir) {
        ReadCompat.change("supplier", pos, cir.getReturnValue().left().orElse(Optional.empty()).orElse(null));
    }
}

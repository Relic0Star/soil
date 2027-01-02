package dev.regionforge.mixin;

import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.concurrent.CompletableFuture;

@Mixin(targets="net.minecraft.world.level.chunk.storage.IOWorker$PendingStore",remap=false)
public interface PendingStoreAccess {
    @Accessor("f_63565_") CompoundTag regionforge$data();
    @Accessor("f_63566_") CompletableFuture<Void> regionforge$result();
}

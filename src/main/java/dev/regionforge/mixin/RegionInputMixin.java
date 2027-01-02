package dev.regionforge.mixin;

import dev.regionforge.runtime.ChunkReads;
import dev.regionforge.core.RegionReadGuard;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.io.*;

@Mixin(value = RegionFile.class, remap = false)
abstract class RegionInputMixin {
    // External .mcc streams are live file handles. Only a private byte array
    // can leave the I/O mailbox. Do not replace or wrap the original stream.
    @Inject(method = "m_63650_", at = @At("RETURN"), require = 0)
    private void regionforge$memoryStream(ChunkPos pos, byte version, InputStream raw,
                                          CallbackInfoReturnable<DataInputStream> cir) {
        var decoded=cir.getReturnValue();
        if (((Object)this).getClass() == RegionFile.class && RegionReadGuard.memory(version,raw,decoded))
            ChunkReads.mark(decoded);
    }
}

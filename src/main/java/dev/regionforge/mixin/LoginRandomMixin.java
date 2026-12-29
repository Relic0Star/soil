package dev.regionforge.mixin;

import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Netty event loops may construct login listeners concurrently. The original
 * source belongs to the listener class, not to a connection. Only serialize
 * this single draw. Leave the source, result and login protocol unchanged.
 */
@Mixin(value = ServerLoginPacketListenerImpl.class, remap = false)
abstract class LoginRandomMixin {
    @Redirect(method = "<init>", require = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/RandomSource;m_188502_()I"))
    private int regionforge$loginDraw(RandomSource source) {
        synchronized (source) { return source.nextInt(); }
    }
}

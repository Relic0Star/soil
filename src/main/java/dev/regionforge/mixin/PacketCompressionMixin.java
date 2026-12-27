package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.PacketMode;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.util.zip.Deflater;
import net.minecraft.network.CompressionEncoder;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Each channel owns its original Deflater. The vanilla encoder calls reset
 * after a packet. Change only the compression level before the next input.
 * No packet buffers, callbacks or world objects cross threads here.
 */
@Mixin(value = CompressionEncoder.class, remap = false)
abstract class PacketCompressionMixin {
    @Shadow @Final private Deflater f_129445_;
    @Shadow private int f_129446_;
    @Unique private boolean regionforge$fast;

    @Inject(method = "encode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Lio/netty/buffer/ByteBuf;)V",
            at = @At("HEAD"), require = 0)
    private void regionforge$level(ChannelHandlerContext ctx, ByteBuf input, ByteBuf output, CallbackInfo ci) {
        if (((Object)this).getClass() != CompressionEncoder.class) return;
        int size = input.readableBytes();
        if (size < f_129446_) return;
        var engine = RegionForge.engine();
        boolean fast = PacketMode.fast(engine != null && engine.fastPackets(), size, f_129446_);
        if (fast != regionforge$fast) {
            PacketMode.apply(f_129445_, fast);
            regionforge$fast = fast;
        }
        if (fast) engine.recordPacket(size);
    }
}

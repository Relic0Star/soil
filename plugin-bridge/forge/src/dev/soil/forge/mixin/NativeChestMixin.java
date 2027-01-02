package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import java.util.OptionalInt;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

/** Forge 47.4.32 has created the menu but has yet to send or install it. */
@Mixin(value=ServerPlayer.class,remap=false)
abstract class NativeChestMixin {
    @Inject(method="m_5893_(Lnet/minecraft/world/MenuProvider;)Ljava/util/OptionalInt;",
            at=@At(value="NEW",target="net/minecraft/network/protocol/game/ClientboundOpenScreenPacket"),
            locals=LocalCapture.CAPTURE_FAILHARD,cancellable=true,require=1,allow=1)
    private void soil$nativeOpen(MenuProvider provider,CallbackInfoReturnable<OptionalInt> cir,
                                 AbstractContainerMenu menu) {
        if (PacketHooks.denyNativeOpen((ServerPlayer)(Object)this,menu))
            cir.setReturnValue(OptionalInt.empty());
    }
}

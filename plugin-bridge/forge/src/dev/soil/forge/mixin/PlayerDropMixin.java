package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Forge has checked onDroppedByPlayer. Do not remove anything until the
 * preflight succeeds. A later ItemTossEvent can still take over the drop. */
@Mixin(value=ServerPlayer.class,remap=false)
abstract class PlayerDropMixin {
    @Inject(method="m_182294_(Z)Z",at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/entity/player/Inventory;m_182403_(Z)Lnet/minecraft/world/item/ItemStack;"),
            cancellable=true,require=1,allow=1)
    private void soil$drop(boolean all,CallbackInfoReturnable<Boolean> cir) {
        if (PacketHooks.denyDrop((ServerPlayer)(Object)this,all)) cir.setReturnValue(false);
    }
}

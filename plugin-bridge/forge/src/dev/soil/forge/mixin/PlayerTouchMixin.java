package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Player-side interaction and pickup decisions that run before the native action. */
@Mixin(value=Player.class,remap=false)
abstract class PlayerTouchMixin {
    @Unique private static final String INTERACT="m_36157_(Lnet/minecraft/world/entity/Entity;"+
            "Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;";
    // Hook the decision before both Entity.interact and the living-entity item fallback.
    @Redirect(method=INTERACT,at=@At(value="INVOKE",target=
            "Lnet/minecraftforge/common/ForgeHooks;onInteractEntity(Lnet/minecraft/world/entity/player/Player;"+
            "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;"),
            require=1,allow=1)
    private InteractionResult soil$ordinary(Player player,Entity target,InteractionHand hand) {
        return PacketHooks.useEntity(player,target,hand,null);
    }
    @Redirect(method=INTERACT,at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/item/ItemStack;m_41777_()Lnet/minecraft/world/item/ItemStack;"),require=1,allow=1)
    private ItemStack soil$copy(ItemStack held,Entity target,InteractionHand hand) {
        return PacketHooks.copyInteractionHand(held,(Player)(Object)this,target,hand);
    }
    @Redirect(method=INTERACT,at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/entity/Entity;m_6096_(Lnet/minecraft/world/entity/player/Player;"+
            "Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;"),require=1,allow=1)
    private InteractionResult soil$interact(Entity target,Player player,InteractionHand hand) {
        return PacketHooks.interactTarget(target,player,hand);
    }
    @Inject(method="m_36277_(Lnet/minecraft/world/entity/Entity;)V",at=@At("HEAD"),cancellable=true,require=1,allow=1)
    private void soil$touch(Entity target,CallbackInfo ci) {
        if (target.getClass()==ItemEntity.class && PacketHooks.staleTouch((Player)(Object)this,(ItemEntity)target))
            ci.cancel();
    }
}

package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value=ArmorStand.class,remap=false)
abstract class StandSwapMixin {
    @Unique private static final String INTERACT="m_7111_(Lnet/minecraft/world/entity/player/Player;"+
            "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;";
    @Unique private static final String SWAP="m_31588_(Lnet/minecraft/world/entity/player/Player;"+
            "Lnet/minecraft/world/entity/EquipmentSlot;Lnet/minecraft/world/item/ItemStack;"+
            "Lnet/minecraft/world/InteractionHand;)Z";

    @Inject(method=INTERACT,at=@At("HEAD"),cancellable=true,require=1,allow=1)
    private void soil$enter(Player player,Vec3 hit,InteractionHand hand,CallbackInfoReturnable<InteractionResult> ci) {
        if (!PacketHooks.enterStand((ArmorStand)(Object)this,player,hit,hand)) ci.setReturnValue(InteractionResult.FAIL);
    }

    @Inject(method=INTERACT,at=@At(value="INVOKE",target="Lnet/minecraft/world/entity/decoration/ArmorStand;"+SWAP),
            require=2,allow=2)
    private void soil$arm(Player player,Vec3 hit,InteractionHand hand,CallbackInfoReturnable<InteractionResult> ci) {
        PacketHooks.standSwap((ArmorStand)(Object)this,player,hit,hand,true);
    }

    // A locked slot returns before reaching any of the three write sites.
    @Inject(method=INTERACT,at=@At(value="INVOKE",target="Lnet/minecraft/world/entity/decoration/ArmorStand;"+SWAP,
            shift=At.Shift.AFTER),require=2,allow=2)
    private void soil$disarm(Player player,Vec3 hit,InteractionHand hand,CallbackInfoReturnable<InteractionResult> ci) {
        PacketHooks.standSwap((ArmorStand)(Object)this,player,hit,hand,false);
    }

    // Creative copy, survival split and direct exchange are mutually exclusive. All slot locks ran first.
    @Inject(method=SWAP,at={
            @At(value="INVOKE",target="Lnet/minecraft/world/item/ItemStack;m_255036_(I)Lnet/minecraft/world/item/ItemStack;"),
            @At(value="INVOKE",target="Lnet/minecraft/world/item/ItemStack;m_41620_(I)Lnet/minecraft/world/item/ItemStack;"),
            @At(value="INVOKE",target="Lnet/minecraft/world/entity/decoration/ArmorStand;m_8061_("+
                    "Lnet/minecraft/world/entity/EquipmentSlot;Lnet/minecraft/world/item/ItemStack;)V",ordinal=2)},
            cancellable=true,require=3,allow=3)
    private void soil$swap(Player player,EquipmentSlot slot,ItemStack held,InteractionHand hand,
                           CallbackInfoReturnable<Boolean> ci) {
        if (PacketHooks.denyStandWrite((ArmorStand)(Object)this,player,slot,held,hand)) ci.setReturnValue(false);
    }
}

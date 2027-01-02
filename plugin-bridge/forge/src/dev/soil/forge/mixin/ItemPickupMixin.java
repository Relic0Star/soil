package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import java.util.UUID;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** 47.4.32 checks Forge's result, the final delay and target before this call. */
@Mixin(value=ItemEntity.class,remap=false)
abstract class ItemPickupMixin implements PacketHooks.PickupSource {
    @Shadow private int f_31986_;
    @Shadow private UUID f_265881_;
    @Shadow private UUID f_31988_;

    @Override public int soil$pickupDelay() { return f_31986_; }
    @Override public UUID soil$pickupTarget() { return f_265881_; }
    @Override public UUID soil$pickupThrower() { return f_31988_; }

    @Redirect(method="m_6123_(Lnet/minecraft/world/entity/player/Player;)V",at=@At(value="INVOKE",target=
            "Lnet/minecraftforge/event/ForgeEventFactory;onItemPickup(Lnet/minecraft/world/entity/item/ItemEntity;"+
            "Lnet/minecraft/world/entity/player/Player;)I"),require=1,allow=1)
    private int soil$postPickup(ItemEntity entity,Player player) {
        return PacketHooks.postPickup(entity,player);
    }

    @Redirect(method="m_6123_(Lnet/minecraft/world/entity/player/Player;)V",at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/entity/player/Inventory;m_36054_(Lnet/minecraft/world/item/ItemStack;)Z"),
            require=1,allow=1)
    private boolean soil$collect(Inventory inventory,ItemStack stack,Player player) {
        return PacketHooks.collect((ItemEntity)(Object)this,inventory,stack,player,this);
    }
}

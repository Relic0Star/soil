package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value=HopperBlockEntity.class,remap=false)
abstract class NativeHopperMixin {
    @Unique private static final String MOVE="m_155578_(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;"+
            "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/HopperBlockEntity;"+
            "Ljava/util/function/BooleanSupplier;)Z";
    @Unique private static final String PULL="m_155552_(Lnet/minecraft/world/level/Level;"+
            "Lnet/minecraft/world/level/block/entity/Hopper;)Z";
    @Unique private static final String PICKUP="Lnet/minecraft/world/level/block/entity/HopperBlockEntity;"+
            "m_59331_(Lnet/minecraft/world/Container;Lnet/minecraft/world/entity/item/ItemEntity;)Z";

    // Forge 47.4.32 changes the final parameter from Container to HopperBlockEntity.
    @Inject(method="ejectItems(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;"+
            "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/HopperBlockEntity;)Z",
            at=@At("HEAD"),cancellable=true,require=1,allow=1)
    private static void soil$push(Level level,BlockPos pos,BlockState state,HopperBlockEntity hopper,
                                  CallbackInfoReturnable<Boolean> cir) {
        if (PacketHooks.denyPush(level,pos,state,hopper)) cir.setReturnValue(false);
    }

    // A refused push still permits an independent pull. Do not continue the
    // old call if the listener replaced or powered the initiating block.
    @Inject(method=MOVE,at=@At(value="INVOKE_ASSIGN",target="Lnet/minecraft/world/level/block/entity/"+
            "HopperBlockEntity;ejectItems(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;"+
            "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/HopperBlockEntity;)Z"),
            cancellable=true,require=1,allow=1)
    private static void soil$afterPush(Level level,BlockPos pos,BlockState state,HopperBlockEntity hopper,
                                      BooleanSupplier pull,CallbackInfoReturnable<Boolean> cir) {
        if (PacketHooks.staleHopper(level,pos,state,hopper)) cir.setReturnValue(false);
    }

    // A previous push can have succeeded before a pull callback invalidated
    // the initiator. Do not apply cooldowns or issue updates to its replacement.
    @Inject(method=MOVE,at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/level/block/entity/HopperBlockEntity;m_59395_(I)V"),
            cancellable=true,require=1,allow=1)
    private static void soil$beforeCooldown(Level level,BlockPos pos,BlockState state,HopperBlockEntity hopper,
                                            BooleanSupplier pull,CallbackInfoReturnable<Boolean> cir) {
        if (PacketHooks.removedHopper(level,hopper)) cir.setReturnValue(true);
    }

    @Inject(method=PULL,at=@At("HEAD"),cancellable=true,require=1,allow=1)
    private static void soil$pull(Level level,Hopper hopper,CallbackInfoReturnable<Boolean> cir) {
        if (PacketHooks.denyPull(level,hopper)) cir.setReturnValue(false);
    }

    @Redirect(method=PULL,at=@At(value="INVOKE",target="Lnet/minecraft/world/level/block/entity/HopperBlockEntity;"+
            "m_155589_(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/entity/Hopper;)Ljava/util/List;"),
            require=1,allow=1)
    private static List<ItemEntity> soil$candidates(Level level,Hopper hopper) {
        return PacketHooks.hopperCandidates(level,hopper,HopperBlockEntity.getItemsAtAndAbove(level,hopper));
    }

    @Redirect(method=PULL,at=@At(value="INVOKE",target=PICKUP),require=1,allow=1)
    private static boolean soil$pickupAbove(Container container,ItemEntity item,Level level,Hopper hopper) {
        return !PacketHooks.denyHopperPickup(level,container,item) && HopperBlockEntity.addItem(container,item);
    }

    @Redirect(method="m_155584_(Lnet/minecraft/world/level/block/entity/HopperBlockEntity;"+
            "Lnet/minecraft/world/entity/Entity;)Z",at=@At(value="INVOKE",target=PICKUP),require=1,allow=1)
    private static boolean soil$pickupInside(Container container,ItemEntity item,HopperBlockEntity hopper,
                                            net.minecraft.world.entity.Entity source) {
        return !PacketHooks.denyHopperPickup(hopper.getLevel(),container,item) && HopperBlockEntity.addItem(container,item);
    }
}

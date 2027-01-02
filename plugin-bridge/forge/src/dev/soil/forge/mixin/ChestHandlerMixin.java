package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.core.Direction;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.items.wrapper.InvWrapper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Remember only a pair Forge already resolved. Resolving a new handler can load the far chunk. */
@Mixin(value=ChestBlockEntity.class,remap=false)
abstract class ChestHandlerMixin implements PacketHooks.CachedChest {
    @Shadow private LazyOptional<IItemHandlerModifiable> chestHandler;
    @Unique private LazyOptional<?> soil$owner;
    @Unique private CompoundContainer soil$pair;

    @Inject(method="createHandler()Lnet/minecraftforge/items/IItemHandlerModifiable;",
            at=@At("RETURN"),require=1)
    private void soil$remember(CallbackInfoReturnable<IItemHandlerModifiable> cir) {
        var value=cir.getReturnValue();
        soil$pair=value instanceof InvWrapper wrapper && value.getClass()==InvWrapper.class &&
                wrapper.getInv() instanceof CompoundContainer pair && pair.getClass()==CompoundContainer.class ? pair : null;
        soil$owner=soil$pair==null ? null : chestHandler;
    }

    @Inject(method={"m_155250_(Lnet/minecraft/world/level/block/state/BlockState;)V","invalidateCaps()V"},
            at=@At("RETURN"),require=2)
    private void soil$forget(CallbackInfo ci) {
        // A listener can resolve a replacement while Forge invalidates the old handler.
        if (chestHandler!=soil$owner || chestHandler==null) {
            soil$pair=null;
            soil$owner=null;
        }
    }

    @Override public CompoundContainer soil$resolvedPair(Direction side,LazyOptional<?> actual) {
        var owner=soil$owner;
        if (owner==null || owner!=chestHandler || !owner.isPresent()) return null;
        if (actual==null) actual=((ChestBlockEntity)(Object)this).getCapability(ForgeCapabilities.ITEM_HANDLER,side);
        return actual==owner && owner==chestHandler ? soil$pair : null;
    }
}

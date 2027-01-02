package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.runtime.LivePhase;
import dev.regionforge.runtime.ActorTicks;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.fluids.FluidType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value = ItemEntity.class, remap = false, priority = 900)
abstract class ItemMergeMixin {
    // Yield to existing redirects. MixinPolicy keeps drops on their owner
    // unless all guarded call sites actually landed in ItemEntity.tick.
    @Redirect(method = "m_8119_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/item/ItemStack;onEntityItemUpdate(Lnet/minecraft/world/entity/item/ItemEntity;)Z"))
    private boolean regionforge$itemUpdate(ItemStack stack, ItemEntity item) {
        var scope = LivePhase.scope();
        if (scope == null || ActorTicks.stockItem(stack)) return stack.onEntityItemUpdate(item);
        scope.check(item.level());
        return scope.call(ITEM_UPDATE, stack, () -> stack.onEntityItemUpdate(item));
    }

    @Redirect(method = "m_8119_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/item/ItemEntity;m_20073_()Z"))
    private boolean regionforge$itemCurrents(ItemEntity item) {
        return LivePhase.tickFluids(item);
    }

    @Redirect(method = "m_8119_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraftforge/fluids/FluidType;setItemMovement(Lnet/minecraft/world/entity/item/ItemEntity;)V"))
    private void regionforge$itemFluid(FluidType fluid, ItemEntity item) {
        var scope = LivePhase.scope();
        if (scope == null) fluid.setItemMovement(item);
        else {
            scope.check(item.level());
            scope.perform(FLUID_ITEM_MOVEMENT, () -> fluid.setItemMovement(item));
        }
    }

    @Redirect(method = "m_8119_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/block/state/BlockState;getFriction(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)F"))
    private float regionforge$itemFriction(BlockState state, LevelReader world, BlockPos pos, Entity item) {
        return LivePhase.friction(state, world, pos, item);
    }

    // A mod can replace the stack or shorten its lifetime during movement.
    // The admission check at the start of a visit is no longer sufficient.
    @Redirect(method = "m_8119_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/item/ItemEntity;m_32070_()Z"))
    private boolean regionforge$itemMergeable(ItemEntity item) {
        var scope = LivePhase.scope();
        var access = (ItemMergeAccess) item;
        if (scope == null || ActorTicks.stockItem(item.getItem())) return access.regionforge$canMerge();
        scope.check(item.level());
        return scope.call(ITEM_MERGE_CHECK, access::regionforge$canMerge);
    }

    // Redirect the caller. Cancelling at the method head and then reentering
    // it on the owner can run another mod's entry hook twice.
    @Redirect(method = "m_8119_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/item/ItemEntity;m_32069_()V"))
    private void regionforge$itemScan(ItemEntity item) {
        var scope = LivePhase.scope();
        var access = (ItemMergeAccess) item;
        if (scope == null) { access.regionforge$scan(); return; }
        scope.check(item.level());
        if (!ActorTicks.stockItem(item.getItem()) || !scope.deferMerge(item))
            scope.perform(ITEM_MERGE_SCAN, access::regionforge$scan);
    }

    @Redirect(method = "m_8119_()V", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraftforge/event/ForgeEventFactory;onItemExpire(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/item/ItemStack;)I"))
    private int regionforge$itemExpire(ItemEntity item, ItemStack stack) {
        var scope = LivePhase.scope();
        if (scope == null) return ForgeEventFactory.onItemExpire(item, stack);
        scope.check(item.level());
        return scope.call(ITEM_EXPIRE, stack, () -> ForgeEventFactory.onItemExpire(item, stack));
    }
}

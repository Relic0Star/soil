package dev.regionforge.mixin;

import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = ItemEntity.class, remap = false)
public interface ItemMergeAccess {
    @Invoker("m_32070_") boolean regionforge$canMerge();
    @Invoker("m_32015_") void regionforge$tryMerge(ItemEntity other);
    @Invoker("m_32069_") void regionforge$scan();
}

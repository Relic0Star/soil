package dev.regionforge.runtime;

import dev.regionforge.api.InventorySnapshot;
import dev.regionforge.api.InventorySnapshot.Slot;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.function.BooleanSupplier;

/** Owner-only evidence. Neither this binding nor its NBT is given to a worker. */
final class InventoryBinding {
    private static final int MAX_SLOTS = 256;
    private static final int MAX_BYTES = 256 * 1024;
    private final BlockEntity target;
    private final Direction face;
    private final LazyOptional<IItemHandler> capability;
    private final IItemHandler handler;
    private CompoundTag[] contents;

    InventoryBinding(BlockEntity target, Direction face, BooleanSupplier open) {
        this.target = target;
        this.face = face;
        capability = open.getAsBoolean() ? target.getCapability(ForgeCapabilities.ITEM_HANDLER,face) : LazyOptional.empty();
        handler = open.getAsBoolean() ? capability.resolve().orElse(null) : null;
    }

    boolean present() {
        return handler != null && capability.isPresent();
    }

    private boolean readable(BooleanSupplier open) {
        return open.getAsBoolean() && present();
    }

    // ItemStack.save encodes Count as a byte. Store the handler's actual
    // integer separately, including for high-capacity modded inventories.
    private static CompoundTag identity(ItemStack stack) {
        var tag = stack.save(new CompoundTag());
        tag.remove("Count");
        return tag;
    }

    /** The owner distinguishes a stopped or invalidated read from a budget rejection. */
    InventorySnapshot capture(BooleanSupplier open) {
        if (!readable(open)) return null;
        int count = handler.getSlots();
        if (count < 0 || count > MAX_SLOTS) return null;
        contents = new CompoundTag[count];
        var slots = new ArrayList<Slot>(count);
        var variants = new HashMap<CompoundTag,Integer>();
        int remaining = MAX_BYTES;
        for (int i=0;i<count;i++) {
            if (!readable(open)) return null;
            int limit = handler.getSlotLimit(i);
            if (!readable(open)) return null;
            var stack = handler.getStackInSlot(i);
            if (!readable(open)) return null;
            if (stack.isEmpty()) {
                slots.add(new Slot("",0,limit,0));
                continue;
            }
            int amount = stack.getCount();
            var tag = identity(stack);
            if (!readable(open)) return null;
            int size = tag.sizeInBytes();
            if (size < 0 || size > remaining) return null;
            remaining -= size;
            // A capability serializer can return a live, mutable sub-tag.
            var saved = contents[i] = tag.copy();
            int variant = variants.computeIfAbsent(saved, ignored -> variants.size()+1);
            slots.add(new Slot(saved.getString("id"),amount,limit,variant));
        }
        return new InventorySnapshot(slots);
    }

    boolean matches(InventorySnapshot snapshot, BooleanSupplier open) {
        if (!open.getAsBoolean() || !present()) return false;
        var current = target.getCapability(ForgeCapabilities.ITEM_HANDLER,face);
        // A fresh optional may wrap the same handler. Both views must stay valid.
        BooleanSupplier valid = () -> readable(open) && current.isPresent();
        if (!valid.getAsBoolean() || current.resolve().orElse(null) != handler
                || !valid.getAsBoolean() || handler.getSlots() != contents.length) return false;
        for (int i=0;i<contents.length;i++) {
            if (!valid.getAsBoolean()) return false;
            var slot = snapshot.slots().get(i);
            if (handler.getSlotLimit(i) != slot.limit() || !valid.getAsBoolean()) return false;
            var stack = handler.getStackInSlot(i);
            if (!valid.getAsBoolean() || stack.isEmpty() != slot.empty() || stack.getCount() != slot.count()) return false;
            if (!slot.empty() && (!contents[i].equals(identity(stack)) || !valid.getAsBoolean()
                    || stack.getCount()!=slot.count())) return false;
        }
        // A serializer or getter can change the provider while leaving the
        // previous LazyOptional valid. Re-resolve the face after the last read.
        if (!valid.getAsBoolean() || handler.getSlots()!=contents.length || !valid.getAsBoolean() || !present())
            return false;
        var after = target.getCapability(ForgeCapabilities.ITEM_HANDLER,face);
        return valid.getAsBoolean() && after.resolve().orElse(null)==handler
                && valid.getAsBoolean() && after.isPresent() && present();
    }
}

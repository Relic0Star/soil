package dev.regionforge.api;

import java.util.List;

/**
 * Immutable input to a sided inventory plan. Slots are in handler order.
 * Variant numbers compare serialized item identity (including tag and
 * ForgeCaps, excluding count) within this snapshot only. They do not imply
 * that a particular insertion or extraction is allowed.
 */
public record InventorySnapshot(List<Slot> slots) {
    public InventorySnapshot { slots = List.copyOf(slots); }

    /** Empty slots have itemId "", count 0 and variant 0. Counts are full ints. */
    public record Slot(String itemId, int count, int limit, int variant) {
        public boolean empty() { return count == 0; }
    }
}

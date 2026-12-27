package dev.regionforge.core;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A small lookup table owned by one worker. Its answers are legal only
 * inside a single uninterrupted OwnerGate read. The owner can unload or
 * promote chunks at any handoff and between any two visitor callbacks.
 *
 * Each of the four slots has a full key. We only cache a positive lookup,
 * never a missing future or a block state. Replacing an entry on a collision
 * costs another lookup and cannot substitute a neighbouring chunk.
 */
public final class ReadLease<V> {
    private final OwnerGate gate;
    private final long[] keys;
    private final Object[] values;
    private int valid;
    private long hits, misses;
    private boolean visiting;

    public ReadLease(OwnerGate gate, boolean useCache) {
        this.gate = Objects.requireNonNull(gate);
        keys = useCache ? new long[4] : null;
        values = useCache ? new Object[4] : null;
    }

    public <T> void read(T value, Consumer<? super T> action) {
        if (visiting) throw new IllegalStateException("Nested region read");
        visiting = true;
        try { gate.read(value, action); }
        finally {
            // Invalidate before any code can begin the next read. Strong
            // references are bounded to four chunks and die with the lane.
            valid = 0;
            visiting = false;
        }
    }

    /** One logical lease per entry, even when adjacent entries share the
     * underlying lock. Never retain a chunk across visitors or owner calls. */
    public <T> void readAll(List<T> items, Consumer<? super T> action) {
        if (visiting) throw new IllegalStateException("Nested region read");
        gate.readBatch(items, value -> {
            visiting = true;
            try { action.accept(value); }
            finally { valid = 0; visiting = false; }
        });
    }

    public <T> T call(Supplier<T> action) {
        if (!visiting) throw new IllegalStateException("No current region read");
        valid = 0;
        return gate.call(action);
    }

    private static int slot(long key) {
        return (int) ((key & 1L) | ((key >>> 31) & 2L));
    }

    @SuppressWarnings("unchecked")
    public V lookup(long key) {
        if (!visiting) throw new IllegalStateException("No current region read");
        if (keys == null) return null;
        int index = slot(key);
        if ((valid & (1 << index)) != 0 && keys[index] == key) {
            hits++;
            return (V) values[index];
        }
        misses++;
        return null;
    }

    public V remember(long key, V full) {
        if (!visiting) throw new IllegalStateException("No current region read");
        if (keys != null && full != null) {
            int index = slot(key);
            keys[index] = key;
            values[index] = full;
            valid |= 1 << index;
        }
        return full;
    }

    public long hits() { return hits; }
    public long misses() { return misses; }
}

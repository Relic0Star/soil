package dev.regionforge.core;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * A bounded secondary index of identity-stable entries, never their values.
 * In 1.20.1 the backing map only accepts new, previously undefined IDs.
 * The caller admits entries returned by a successful locked lookup, and
 * checks accessor identity before using a hit. High IDs always fall back.
 */
public final class DataIndex<T> {
    private final ReentrantReadWriteLock guard;
    private final AtomicReferenceArray<T> slots = new AtomicReferenceArray<>(32);

    public DataIndex(ReentrantReadWriteLock guard) {
        this.guard = Objects.requireNonNull(guard);
    }

    public boolean remember(int id, T entry) {
        return id >= 0 && id < slots.length() && entry != null
                && slots.getAcquire(id) == null && slots.compareAndSet(id, null, entry);
    }

    public T lookup(int id) {
        // Observe the same write-lock state used by define and assignValues.
        // A current writer requires the original blocking lookup. As in
        // vanilla the data value itself is read after the lookup returns.
        return id >= 0 && id < slots.length() && !guard.isWriteLocked() ? slots.getAcquire(id) : null;
    }
}

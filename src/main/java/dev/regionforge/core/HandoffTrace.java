package dev.regionforge.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Supplier;

/** Optional per-server diagnostics. Never retain a world, actor, thread, callback or failure in history. */
public final class HandoffTrace {
    public static final int MAX_CAPACITY = 1024;

    public record Region(String dimension, String phase, int cellChunks, int rootX, int rootZ) {}
    public record Event(long sequence, long timestampMs, Region region, HandoffOperation operation,
                        String sourceThread, long sourceId, String targetThread, long targetId,
                        long queueNanos, long executionNanos, long totalNanos, boolean success) {
        /** From callback completion until the worker resumes, including batch notification and read-lock reacquisition. */
        public long resumeNanos() { return totalNanos - queueNanos - executionNanos; }
    }
    public record Snapshot(boolean recording, int capacity, long total, List<Event> events) {
        public Snapshot { events = List.copyOf(events); }
        public long overwritten() { return Math.max(0, total - capacity); }
        public long unavailable() { return total - overwritten() - events.size(); }
    }

    private static final Snapshot EMPTY = new Snapshot(false, 0, 0, List.of());
    private volatile Ring active;
    private Snapshot frozen = EMPTY;

    // Only control operations share this monitor. A worker never waits on a
    // query, and a callback in flight cannot write into a later recording.
    public synchronized void start(int capacity) {
        if (capacity < 1 || capacity > MAX_CAPACITY) throw new IllegalArgumentException("Invalid trace capacity");
        active = new Ring(capacity);
        frozen = EMPTY;
    }

    public synchronized void stop() {
        Ring ring = active;
        if (ring == null) return;
        active = null;
        frozen = ring.snapshot(false);
    }

    public synchronized void clear() {
        if (active != null) active = new Ring(active.slots.length());
        frozen = EMPTY;
    }

    public synchronized Snapshot snapshot() {
        return active == null ? frozen : active.snapshot(true);
    }

    /** One optional context per live group, only for workers with a read lease. */
    public Lane lane(String dimension, String phase, int cellChunks, int rootX, int rootZ) {
        return active == null ? null : new Lane(new Region(dimension, phase, cellChunks, rootX, rootZ));
    }

    public final class Lane {
        private final Region region;
        private Lane(Region region) { this.region = region; }

        public <T> T call(ReadLease<?> lease, HandoffOperation operation, Supplier<T> job) {
            Ring ring = active;
            // Let the original gate reject an invalid callback before enqueueing.
            if (ring == null || job == null) return lease.call(job);
            var timed = new Timed<>(job);
            try {
                return lease.call(timed);
            } finally {
                // The gate has reacquired the read lock even on failure. A
                // rejected call outside a lease never reached the owner.
                long resumed = System.nanoTime();
                if (timed.targetThread != null && active == ring)
                    ring.publish(region, operation == null ? HandoffOperation.OTHER : operation, timed, resumed);
            }
        }
    }

    // The existing request queue publishes the action. OwnerGate's latch
    // publishes its result back to the same worker, including exceptions.
    private static final class Timed<T> implements Supplier<T> {
        final Supplier<T> action;
        final String sourceThread = Thread.currentThread().getName();
        final long sourceId = Thread.currentThread().getId();
        final long timestampMs = System.currentTimeMillis();
        final long submitted = System.nanoTime();
        String targetThread;
        long targetId, entered, finished;
        boolean success;

        Timed(Supplier<T> action) { this.action = action; }

        @Override public T get() {
            targetThread = Thread.currentThread().getName();
            targetId = Thread.currentThread().getId();
            entered = System.nanoTime();
            try {
                T result = action.get();
                success = true;
                return result;
            } finally {
                finished = System.nanoTime();
            }
        }
    }

    private static final class Ring {
        final AtomicReferenceArray<Event> slots;
        final AtomicLong sequence = new AtomicLong();
        Ring(int capacity) { slots = new AtomicReferenceArray<>(capacity); }

        void publish(Region region, HandoffOperation operation, Timed<?> t, long resumed) {
            long id = sequence.incrementAndGet();
            int index = (int) ((id - 1) % slots.length());
            var event = new Event(id, t.timestampMs, region, operation,
                    t.sourceThread, t.sourceId, t.targetThread, t.targetId,
                    t.entered - t.submitted, t.finished - t.entered, resumed - t.submitted, t.success);
            // Independent dimension owners can finish concurrently. A delayed
            // publisher must never replace a newer event after wraparound.
            Event prior;
            do {
                prior = slots.get(index);
                if (prior != null && prior.sequence() >= id) return;
            } while (!slots.compareAndSet(index, prior, event));
        }

        Snapshot snapshot(boolean recording) {
            long end = sequence.get();
            int size = (int) Math.min(end, slots.length());
            var events = new ArrayList<Event>(size);
            for (long id = end; id > end - size; id--) {
                Event event = slots.get((int) ((id - 1) % slots.length()));
                // Never spin waiting for a producer or mix in a newer wrap.
                // A concurrent gap is reported as unavailable on this read.
                if (event != null && event.sequence() == id) events.add(event);
            }
            return new Snapshot(recording, slots.length(), end, events);
        }
    }
}

package dev.regionforge.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A small server-owner queue for explicit destination preparation. No waiting,
 * callbacks, force-loaded world data or Minecraft dependencies. Time is measured
 * in server ticks. The native ticket also has a finite timeout as a backstop.
 */
public final class ChunkWarmup<K> implements AutoCloseable {
    public static final int LIMIT = 16, INTERVAL = 4, MAX_LOADING = 2;
    public static final int LOAD_TIMEOUT = 600, RETENTION = 1200, GRACE = 40;
    public static final int TICKET_TIMEOUT = LOAD_TIMEOUT + RETENTION + GRACE + LIMIT + 20;

    public interface Driver<K> {
        boolean valid(K key);
        void acquire(K key);
        boolean ready(K key);
        void release(K key);
        void failure(K key, RuntimeException error);
    }
    public enum Result { QUEUED, DUPLICATE, FULL, CLOSED }
    public record Snapshot(int waiting, int loading, int ready, int draining, long released,
                           long timedOut, long expired, long failed, long releaseErrors) {
        public String describe() {
            return "prepare waiting=" + waiting + " loading=" + loading + " ready=" + ready
                    + " draining=" + draining + " limit=" + LIMIT + " released=" + released
                    + " timedOut=" + timedOut + " expired=" + expired + " failed=" + failed
                    + " releaseErrors=" + releaseErrors;
        }
    }
    private enum State { WAITING, LOADING, READY, DRAINING }
    private static final class Entry {
        State state = State.WAITING;
        long deadline;
    }
    private final Driver<K> driver;
    private final Map<K,Entry> entries = new LinkedHashMap<>();
    private long clock, nextStart, released, timedOut, expired, failed, releaseErrors;
    private boolean closed;

    public ChunkWarmup(Driver<K> driver) { this.driver = Objects.requireNonNull(driver); }

    public Result add(K key) {
        Objects.requireNonNull(key);
        if (closed) return Result.CLOSED;
        if (entries.containsKey(key)) return Result.DUPLICATE;
        if (entries.size() == LIMIT) return Result.FULL;
        entries.put(key,new Entry());
        return Result.QUEUED;
    }

    public boolean isReady(K key) {
        Entry entry = entries.get(key);
        return entry != null && entry.state == State.READY;
    }

    public void tick() {
        clock++;
        if (entries.isEmpty()) return;
        int loading = 0;
        boolean retired = false;
        K candidate = null;
        var iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            var pair = iterator.next();
            K key = pair.getKey();
            Entry entry = pair.getValue();
            if (entry.state == State.WAITING) {
                if (candidate == null) candidate = key;
                continue;
            }
            if (entry.state == State.DRAINING) {
                if (!retired && clock >= entry.deadline) {
                    iterator.remove();
                    release(key);
                    retired = true;
                }
                continue;
            }
            try {
                if (!driver.valid(key)) {
                    failed++;
                } else if (entry.state == State.LOADING) {
                    if (driver.ready(key)) {
                        entry.state = State.READY;
                        entry.deadline = clock + RETENTION;
                        continue;
                    }
                    if (clock < entry.deadline) {
                        loading++;
                        continue;
                    }
                    timedOut++;
                } else if (clock >= entry.deadline) {
                    expired++;
                    if (retired) {
                        entry.state = State.DRAINING;
                        continue;
                    }
                } else if (driver.ready(key)) {
                    continue;
                } else failed++;
            } catch (RuntimeException error) {
                failed++;
                driver.failure(key,error);
            }
            iterator.remove();
            release(key);
            retired = true;
        }
        if (candidate == null || loading >= MAX_LOADING || clock < nextStart) return;
        nextStart = clock + INTERVAL;
        Entry entry = entries.get(candidate);
        try {
            if (driver.valid(candidate)) {
                entry.state = State.LOADING;
                entry.deadline = clock + LOAD_TIMEOUT;
                driver.acquire(candidate);
                return;
            }
        } catch (RuntimeException error) {
            // An add may throw after changing native state. Remove our own key only.
            if (entry.state == State.LOADING) release(candidate);
            driver.failure(candidate,error);
        }
        failed++;
        entries.remove(candidate);
    }

    /** Stop accepting these destinations as ready. Give player tickets time to take over. */
    public int clear() {
        int changed = 0;
        var iterator = entries.values().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.state == State.DRAINING) continue;
            changed++;
            if (entry.state == State.WAITING) iterator.remove();
            else {
                entry.state = State.DRAINING;
                entry.deadline = clock + GRACE;
            }
        }
        return changed;
    }

    private void release(K key) {
        try {
            driver.release(key);
            released++;
        } catch (RuntimeException error) {
            releaseErrors++;
            driver.failure(key,error);
        }
    }

    /** Immediate cleanup for mode changes and shutdown, even with incomplete loads. */
    public void reset() {
        for (var entry : entries.entrySet()) {
            if (entry.getValue().state != State.WAITING) release(entry.getKey());
        }
        entries.clear();
        nextStart = clock;
    }
    @Override public void close() { closed = true; reset(); }

    public Snapshot snapshot() {
        int waiting = 0, loading = 0, ready = 0, draining = 0;
        for (var entry : entries.values()) switch (entry.state) {
            case WAITING -> waiting++;
            case LOADING -> loading++;
            case READY -> ready++;
            case DRAINING -> draining++;
        }
        return new Snapshot(waiting,loading,ready,draining,released,timedOut,expired,failed,releaseErrors);
    }
}

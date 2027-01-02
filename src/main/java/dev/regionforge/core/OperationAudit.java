package dev.regionforge.core;

import dev.regionforge.core.Compatibility.Feature;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Optional, bounded per-server observations. Keys contain registry names only,
 * never objects from a level, player information, positions or inventory data. */
public final class OperationAudit {
    public static final int MAX_KEYS = 256;
    public enum Route { REGION, DIMENSION, CLOCK_APPLIED, OWNER, HANDOFF, UNEXPECTED }
    public record Key(Feature feature, String operation, Route route, String reason, String subject) {}
    public record Row(Key key, long count, long failures, long nanos) {}
    public record Snapshot(boolean recording, long startedMs, long elapsedMs, long dropped, List<Row> rows) {
        public Snapshot { rows = List.copyOf(rows); }
    }
    private static final Snapshot EMPTY = new Snapshot(false, 0, 0, 0, List.of());
    private volatile Window active;
    private Snapshot frozen = EMPTY;

    public Window current() { return active; }
    public synchronized void start() { active = new Window(); frozen = EMPTY; }
    public synchronized void stop() {
        var old = active;
        if (old == null) return;
        active = null;
        frozen = old.snapshot(false);
    }
    public synchronized void clear() {
        if (active != null) active = new Window();
        frozen = EMPTY;
    }
    public synchronized Snapshot snapshot() { return active == null ? frozen : active.snapshot(true); }

    private static final class Counter {
        final LongAdder count = new LongAdder(), failures = new LongAdder(), nanos = new LongAdder();
    }

    /** A lane keeps its original window. Late completion cannot enter another session.
     * Only first registration of a key takes a lock. No lock spans a world operation. */
    public static final class Window {
        private final long started = System.nanoTime(), startedMs = System.currentTimeMillis();
        private final ConcurrentHashMap<Key,Counter> rows = new ConcurrentHashMap<>();
        private final LongAdder dropped = new LongAdder();
        private Window() {}

        public void record(Feature feature, String operation, Route route, String reason, String subject) {
            add(new Key(feature, operation, route, reason, subject), 0, true);
        }

        public void handoff(Feature feature, HandoffOperation operation, String subject, long elapsed, boolean success) {
            if (operation == null) operation = HandoffOperation.OTHER;
            add(new Key(feature, operation.name(), Route.HANDOFF, operation.reason.name(), subject), elapsed, success);
        }

        private void add(Key key, long elapsed, boolean success) {
            var counter = rows.get(key);
            if (counter == null) {
                if (rows.size() >= MAX_KEYS && !rows.containsKey(key)) { dropped.increment(); return; }
                synchronized (rows) {
                    counter = rows.get(key);
                    if (counter == null) {
                        if (rows.size() >= MAX_KEYS) { dropped.increment(); return; }
                        counter = new Counter();
                        rows.put(key, counter);
                    }
                }
            }
            counter.count.increment();
            if (!success) counter.failures.increment();
            if (elapsed > 0) counter.nanos.add(elapsed);
        }

        private Snapshot snapshot(boolean recording) {
            var result = new ArrayList<Row>();
            rows.forEach((k, v) -> {
                long failures = v.failures.sum(), nanos = v.nanos.sum(), count = v.count.sum();
                if (count > 0) result.add(new Row(k, count, failures, nanos));
            });
            result.sort(Comparator.comparing(Row::key, Comparator.comparing(Key::feature)
                    .thenComparing(Key::operation).thenComparing(Key::route)
                    .thenComparing(Key::reason).thenComparing(Key::subject)));
            return new Snapshot(recording, startedMs, (System.nanoTime()-started)/1_000_000, dropped.sum(), result);
        }
    }
}

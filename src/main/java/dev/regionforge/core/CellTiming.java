package dev.regionforge.core;

/** One lane under the scheduler lock. Only snapshots scan recent completions. */
final class CellTiming {
    private static final long SECOND = 1_000_000_000L;
    private static final int SIZE = 32; // 20 Hz plus room for deadline jitter
    private final long admitted;
    private long end, work;
    private long[] history;
    private int next, count;

    CellTiming(long now) { admitted = now; }

    void complete(long completedAt, long workNanos) {
        // One-shot jobs and cancelled waiters need no history array.
        if (count > 0) {
            if (history == null) history = new long[2 * SIZE];
            history[next] = end;
            history[next + SIZE] = work;
            if (++next == SIZE) next = 0;
        }
        end = completedAt;
        work = workNanos;
        if (count < SIZE) count++;
    }

    <D> IndependentRegions.Timing<D> snapshot(IndependentRegions.View<D> view, boolean live, long now,
                                              long inFlightNanos, long waitingNanos, boolean parked) {
        // The last empty wakeup may be delayed by other workers. Freeze at the last real pulse.
        if (!live && count > 0) now = end;
        long window = Math.min(SECOND, now - admitted);
        int samples = 0;
        double total = 0;
        while (samples < count) {
            int index = (next + SIZE - samples) % SIZE;
            if (now - (samples == 0 ? end : history[index]) >= SECOND) break;
            total += samples == 0 ? work : history[index + SIZE];
            samples++;
        }
        return new IndependentRegions.Timing<>(view, live, parked, samples, window,
                live && window == SECOND ? Math.min(20, samples) : -1,
                samples == 0 ? -1 : total / samples / 1e6, inFlightNanos, waitingNanos);
    }
}

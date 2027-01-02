package dev.regionforge.core;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * Server-owner only. A sample becomes complete at the NEXT tick start.
 * The elapsed interval includes waits and work between Forge events.
 * The work duration only covers START through END as observed here.
 * No allocation or sorting in the tick path.
 */
public final class TickHealth {
    public static final int HISTORY = 1200;
    private final long[] intervals = new long[HISTORY], work = new long[HISTORY];
    private int next, count;
    private long start, duration, lost;
    // Distinguish successive server processes. The clock is read only at construction.
    private long sequence = System.currentTimeMillis();
    private boolean started, ended;

    public void start(long now) {
        if (started) {
            sequence++;
            long elapsed = now - start;
            if (ended && elapsed > 0 && duration >= 0 && duration <= elapsed) {
                intervals[next] = elapsed;
                work[next] = duration;
                if (++next == HISTORY) next = 0;
                if (count < HISTORY) count++;
            } else {
                // Only report a contiguous window; do not silently hide a gap.
                lost++;
                count = next = 0;
            }
        }
        start = now;
        started = true;
        ended = false;
    }

    public void end(long now) {
        if (!started) return;
        duration = ended ? -1 : now - start;
        ended = true;
    }

    /** Last complete START-to-END sample, excluding idle time. Zero after a gap. */
    public long lastWorkNanos() {
        return count == 0 ? 0 : work[next == 0 ? HISTORY - 1 : next - 1];
    }

    /** No global reset. Multiple operators may measure overlapping intervals. */
    public long mark() { return sequence; }

    /** Refuse empty, overwritten and discontinuous intervals instead of truncating them. */
    public Optional<Window> since(long cursor) {
        if (cursor < 0 || cursor >= sequence || cursor < sequence - count) return Optional.empty();
        return Optional.of(window((int)(sequence - cursor)));
    }

    public record Window(int limit, int samples, long gaps, double tps,
                         double intervalMs, double intervalP95, double intervalMax, int over100,
                         double workMs, double workP95, double workMax, int over50) {
        /** Historical field name. The threshold has always been 50 ms. */
        public int over56() { return over50; }
        public String describe() {
            if (samples == 0) return "health window=" + limit + " samples=0 gaps=" + gaps + " collecting";
            return String.format(Locale.ROOT,
                    "health window=%d samples=%d gaps=%d tps=%.2f intervalMs=%.2f intervalP95=%.2f intervalMax=%.2f intervalOver100=%d"
                    + " workMs=%.2f workP95=%.2f workMax=%.2f workOver56=%d workOver50=%d",
                    limit, samples, gaps, tps, intervalMs, intervalP95, intervalMax, over100, workMs, workP95, workMax, over50, over50);
        }
    }

    public Window window(int limit) {
        if (limit < 1 || limit > HISTORY) throw new IllegalArgumentException("Invalid history size");
        int n = Math.min(count, limit);
        if (n == 0) return new Window(limit,0,lost,0,0,0,0,0,0,0,0,0);
        long[] spans = new long[n], costs = new long[n];
        double total = 0, busy = 0;
        int slowWork = 0, slowIntervals = 0;
        for (int i=0;i<n;i++) {
            int j = (next + HISTORY - 1 - i) % HISTORY;
            long span = spans[i] = intervals[j], cost = costs[i] = work[j];
            if (span > 100_000_000L) slowIntervals++;
            if (cost > 50_000_000L) slowWork++;
            total += span;
            busy += cost;
        }
        Arrays.sort(spans);
        Arrays.sort(costs);
        int p95 = (95*n + 99)/100 - 1;
        return new Window(limit,n,lost,Math.min(20,n*1e9/total),
                total/n/1e6,spans[p95]/1e6,spans[n-1]/1e6,slowIntervals,
                busy/n/1e6,costs[p95]/1e6,costs[n-1]/1e6,slowWork);
    }
}

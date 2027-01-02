package dev.regionforge.core;

import java.util.function.LongSupplier;

/** Passive owner-only measurements of non-overlapping, normally returning saves. */
public final class SaveTimings {
    private final LongSupplier clock;
    private final Samples flush = new Samples(), nonFlush = new Samples();
    private boolean pending, ambiguous, flushing;
    private long start, chunkStart, dropped;
    private int chunkMarks;

    public SaveTimings() { this(System::nanoTime); }
    SaveTimings(LongSupplier clock) { this.clock = clock; }

    public void begin(boolean flush) {
        // A caught exception skips RETURN. With passive hooks we cannot tell
        // that case from recursion. Discard both starts instead of assigning
        // an inner duration to the outer call, then resume at the next tick.
        if (pending || ambiguous) {
            if (pending) dropped = increment(dropped);
            dropped = increment(dropped);
            pending = false;
            ambiguous = true;
            return;
        }
        start = clock.getAsLong();
        chunkMarks = 0;
        flushing = flush;
        pending = true;
    }

    /** The native call to saveAllChunks follows the player-list save. */
    public void chunks() {
        if (!pending) return;
        if (chunkMarks == 0) chunkStart = clock.getAsLong();
        if (chunkMarks < 2) chunkMarks++;
    }

    public void end() {
        if (!pending) return;
        pending = false;
        long end = clock.getAsLong();
        long elapsed = end - start;
        if (elapsed < 0) {
            dropped = increment(dropped);
            return;
        }
        // A missing or duplicate call site invalidates only the split.
        long chunks = end - chunkStart;
        long chunkUs = chunkMarks == 1 && chunks >= 0 && chunks <= elapsed ? chunks / 1_000L : -1;
        (flushing ? flush : nonFlush).record(elapsed / 1_000L,chunkUs);
    }

    public void tickBoundary() {
        if (pending) dropped = increment(dropped);
        pending = ambiguous = false;
    }

    public String status() {
        return "saveFlushCount=" + flush.count + " saveFlushLastUs=" + flush.lastUs + " saveFlushPeakUs=" + flush.peakUs
                + " saveNonFlushCount=" + nonFlush.count + " saveNonFlushLastUs=" + nonFlush.lastUs
                + " saveNonFlushPeakUs=" + nonFlush.peakUs + " saveTimingDropped=" + dropped
                + " saveFlushChunkUs=" + flush.chunkUs + " saveNonFlushChunkUs=" + nonFlush.chunkUs;
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? value : value + 1;
    }

    private static final class Samples {
        long count, lastUs, peakUs, chunkUs;

        void record(long micros, long chunkUs) {
            count = increment(count);
            lastUs = micros;
            peakUs = Math.max(peakUs, micros);
            this.chunkUs = chunkUs;
        }
    }
}

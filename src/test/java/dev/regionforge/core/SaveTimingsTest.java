package dev.regionforge.core;

final class SaveTimingsTest {
    private int checks;
    private long now;
    private final SaveTimings timings = new SaveTimings(() -> now);

    private void expect(long flushCount, long flushLast, long flushPeak,
                        long nonFlushCount, long nonFlushLast, long nonFlushPeak, long dropped) {
        expect(flushCount,flushLast,flushPeak,nonFlushCount,nonFlushLast,nonFlushPeak,dropped,
                flushCount == 0 ? 0 : -1,nonFlushCount == 0 ? 0 : -1);
    }

    private void expect(long flushCount, long flushLast, long flushPeak,
                        long nonFlushCount, long nonFlushLast, long nonFlushPeak, long dropped,
                        long flushChunk, long nonFlushChunk) {
        String expected = "saveFlushCount=" + flushCount + " saveFlushLastUs=" + flushLast
                + " saveFlushPeakUs=" + flushPeak + " saveNonFlushCount=" + nonFlushCount
                + " saveNonFlushLastUs=" + nonFlushLast + " saveNonFlushPeakUs=" + nonFlushPeak
                + " saveTimingDropped=" + dropped + " saveFlushChunkUs=" + flushChunk
                + " saveNonFlushChunkUs=" + nonFlushChunk;
        String actual = timings.status();
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
        checks++;
    }

    private void split() {
        timings.chunks(); // An unmatched marker cannot affect the next sample.
        timings.begin(false);
        now += 2_500;
        timings.chunks();
        now += 7_500;
        timings.end();
        expect(0,0,0,1,10,10,0,0,7);
        timings.begin(true);
        now += 5_000;
        timings.chunks();
        now += 13_000;
        timings.end();
        expect(1,18,18,1,10,10,0,13,7);
        // Another transformer might introduce a second call site.
        timings.begin(true);
        timings.chunks();
        timings.chunks();
        now += 8_000;
        timings.end();
        expect(2,8,18,1,10,10,0,-1,7);
        timings.begin(false);
        now += 4_000;
        timings.end();
        expect(2,8,18,2,4,10,0,-1,-1);
    }

    private void samples() {
        timings.end();
        expect(0, 0, 0, 0, 0, 0, 0);
        timings.begin(false);
        now += 2_000;
        expect(0, 0, 0, 0, 0, 0, 0);
        now += 8_000;
        timings.end();
        expect(0, 0, 0, 1, 10, 10, 0);
        timings.begin(true);
        now += 4_999;
        timings.end();
        expect(1, 4, 4, 1, 10, 10, 0);

        now = Long.MAX_VALUE - 500;
        timings.begin(true);
        now += 2_000;
        timings.end();
        timings.begin(false);
        now += 999;
        timings.end();
        expect(2, 2, 4, 2, 0, 10, 0);
        timings.begin(false);
        now--;
        timings.end();
        expect(2, 2, 4, 2, 0, 10, 1);
    }

    private void recovery() {
        // A missing RETURN must not absorb the duration of the next save.
        timings.begin(false);
        now += 1_000_000_000L;
        timings.tickBoundary();
        timings.begin(true);
        now += 7_000;
        timings.end();
        expect(1, 7, 7, 0, 0, 0, 1);

        // Nested failure caught by the outer save. Only one RETURN arrives.
        timings.begin(false);
        timings.begin(true);
        now += 2_000;
        timings.end();
        expect(1, 7, 7, 0, 0, 0, 3);
        timings.begin(false);
        timings.end();
        expect(1, 7, 7, 0, 0, 0, 4);
        timings.tickBoundary();
        timings.begin(true);
        now += 11_000;
        timings.end();
        expect(2, 11, 11, 0, 0, 0, 4);
    }

    public static int run() {
        var samples = new SaveTimingsTest();
        samples.samples();
        var recovery = new SaveTimingsTest();
        recovery.recovery();
        var split = new SaveTimingsTest();
        split.split();
        return samples.checks + recovery.checks + split.checks;
    }
}

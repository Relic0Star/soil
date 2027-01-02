package dev.regionforge.core;

import dev.regionforge.api.RegionTask.Outcome;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Standalone JDK 17 probe. Each pair drains identical owner work with fixed and
 * adaptive quotas. Only drain calls are timed. JSON lines include warmup runs.
 * No test depends on wall-clock performance or on how quickly the quota adapts.
 */
public final class ClockPressureProbe {
    private static final int TASKS = 8192, BUDGET = 512, ITERATIONS = 8192;
    private enum Phase { CAPTURE, COMMIT }
    private final Thread owner = Thread.currentThread();
    private final boolean[] seen = new boolean[TASKS];
    private final int seed;
    private final Phase phase;
    private int captures, commits, callbacks, wrong;
    private long checksum;

    private ClockPressureProbe(int seed, Phase phase) { this.seed = seed; this.phase = phase; }

    // Fixed instruction count, even on a slower host. Consume every result.
    private static int work(int input) {
        int value = input;
        for (int i = 0; i < ITERATIONS; i++) value = Integer.rotateLeft(31 * value + i, 7);
        return value;
    }

    private final class Job implements RegionMailbox.Work<String> {
        final int id;
        boolean computed;
        Job(int id) { this.id = id; }

        @Override public RegionMailbox.Location<String> capture() {
            if (Thread.currentThread() != owner || captures++ != id) throw new AssertionError("capture order");
            if (phase == Phase.CAPTURE) {
                checksum += work(seed + id);
                return null; // No worker activity in the capture measurement.
            }
            return new RegionMailbox.Location<>("world", (id % 32) * 16, 0);
        }
        @Override public void compute() {
            if (computed || Thread.currentThread() == owner) throw new AssertionError("unexpected computation");
            computed = true;
        }
        @Override public boolean commit() {
            if (!computed || Thread.currentThread() != owner) throw new AssertionError("unexpected commit");
            checksum += work(seed + id);
            commits++;
            return true;
        }
        void complete(Outcome result, Throwable failure) {
            var expected = phase == Phase.CAPTURE ? Outcome.UNLOADED : Outcome.COMMITTED;
            if (Thread.currentThread() != owner || seen[id] || failure != null || result != expected) wrong++;
            seen[id] = true;
            callbacks++;
        }
    }

    private void prepare(IndependentRegions<String> clock) throws InterruptedException {
        // Hold the sole worker until every capture is admitted, then let all
        // results become ready before timing the first commit. No worker joins
        // or polling occur in the measured loop.
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            if (phase == Phase.COMMIT) {
                clock.simulate(new RegionMailbox.Location<>("control", 0, 0), 0, n -> {
                    entered.countDown();
                    try {
                        if (!release.await(30, TimeUnit.SECONDS)) throw new AssertionError("late release");
                    } catch (InterruptedException e) { throw new AssertionError(e); }
                    return n + 1;
                }, 1).orElseThrow();
                if (!entered.await(30, TimeUnit.SECONDS)) throw new AssertionError("worker did not start");
            }
            for (int id = 0; id < TASKS; id++) {
                var job = new Job(id);
                clock.submit(job, 1).result().whenComplete(job::complete);
            }
            if (phase == Phase.CAPTURE) return;
            for (int i = 0; i < TASKS; i += BUDGET) clock.drain();
            if (captures != TASKS || callbacks != 0) throw new AssertionError("early completion");
        } finally { release.countDown(); }
        long start = System.nanoTime();
        while (clock.stats().ready() != TASKS || clock.stats().cells() != 0) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(30))
                throw new AssertionError("stalled setup " + clock.stats());
            Thread.sleep(1);
        }
        if (clock.residents().ticks() != 1 || clock.residents().failed() != 0)
            throw new AssertionError("setup gate failed");
    }

    private void measure(int round, boolean adaptive, long expected) throws InterruptedException {
        var times = new long[TASKS];
        var batches = new int[TASKS];
        int passes = 0;
        long total = 0;
        try (var clock = new IndependentRegions<String>(1, 4, TASKS, BUDGET, owner.getThreadGroup())) {
            prepare(clock);
            while (callbacks < TASKS) {
                int before = callbacks;
                long start = System.nanoTime();
                if (adaptive) clock.drainAdaptive(false);
                else clock.drain();
                long elapsed = System.nanoTime() - start;
                int count = callbacks - before;
                int limit = Math.min(BUDGET, TASKS - before);
                if (count < 1 || count > limit || (!adaptive && count != limit)
                        || wrong != 0 || clock.stats().pending() != TASKS - callbacks)
                    throw new AssertionError("delivery or progress error " + clock.stats());
                times[passes] = elapsed;
                batches[passes++] = count;
                total += elapsed;
            }
            var end = clock.stats();
            int loaded = phase == Phase.COMMIT ? TASKS : 0;
            if (captures != TASKS || commits != loaded || callbacks != TASKS || checksum != expected
                    || end.pending() != 0 || end.ready() != 0 || end.failed() != 0 || end.rejected() != 0
                    || end.steps() != loaded || end.committed() != loaded || end.skipped() != TASKS - loaded)
                throw new AssertionError("incorrect final accounting " + end);
        }
        var sorted = Arrays.copyOf(times, passes);
        Arrays.sort(sorted);
        System.out.printf(Locale.ROOT,
                "{\"round\":%d,\"warmup\":%b,\"phase\":\"%s\",\"mode\":\"%s\",\"seed\":%d,"
                + "\"tasks\":%d,\"budget\":%d,\"iterations\":%d,\"captures\":%d,\"commits\":%d,"
                + "\"callbacks\":%d,\"checksum\":%d,\"passes\":%d,\"totalDrainNs\":%d,\"p95DrainNs\":%d,"
                + "\"maxDrainNs\":%d,\"drainNs\":%s,\"callbacksByDrain\":%s}%n",
                round, round < 0, phase.name().toLowerCase(Locale.ROOT), adaptive ? "adaptive" : "fixed",
                seed, TASKS, BUDGET, ITERATIONS, captures, commits, callbacks, checksum, passes, total,
                sorted[(95 * passes + 99) / 100 - 1], sorted[passes - 1],
                Arrays.toString(Arrays.copyOf(times, passes)), Arrays.toString(Arrays.copyOf(batches, passes)));
    }

    public static void main(String[] args) throws InterruptedException {
        for (int round = -5; round < 15; round++) {
            int seed = (0x5eed + round) * TASKS;
            long expected = 0;
            for (int id = 0; id < TASKS; id++) expected += work(seed + id);
            // Alternate both the phase and the first mode in each pair.
            for (int i = 0; i < 2; i++) {
                var phase = Phase.values()[(round + i) & 1];
                for (int j = 0; j < 2; j++)
                    new ClockPressureProbe(seed, phase).measure(round, ((round + j) & 1) != 0, expected);
            }
        }
    }
}

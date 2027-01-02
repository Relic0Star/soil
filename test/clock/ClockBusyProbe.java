package dev.regionforge.core;

import dev.regionforge.api.RegionTask.Outcome;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Same sustained-pressure workload for both builds. Only owner drains are timed. */
public final class ClockBusyProbe {
    private static final int TASKS = 8192, BUDGET = 512;
    private final Thread owner = Thread.currentThread();
    private final int live;
    private int captures, callbacks, cancelled, unloaded, commits;
    private boolean bad;

    private ClockBusyProbe(boolean mixed) { live = mixed ? 256 : 0; }

    private final class Job implements RegionMailbox.Work<String> {
        final Outcome expected;
        boolean captured, ran, delivered;

        Job(int id) {
            expected = id < live ? Outcome.COMMITTED
                    : live != 0 && id % 4 == 0 ? Outcome.CANCELLED : Outcome.UNLOADED;
        }
        @Override public RegionMailbox.Location<String> capture() {
            if (Thread.currentThread() != owner || captured || expected == Outcome.CANCELLED)
                throw new AssertionError("invalid capture");
            captured = true;
            captures++;
            return expected == Outcome.COMMITTED ? new RegionMailbox.Location<>("world", 0, 0) : null;
        }
        @Override public void compute() {
            if (Thread.currentThread() == owner || ran || expected != Outcome.COMMITTED)
                throw new AssertionError("invalid worker step");
            ran = true;
        }
        @Override public boolean commit() {
            if (Thread.currentThread() != owner || !ran) throw new AssertionError("invalid commit");
            commits++;
            return true;
        }
        void complete(Outcome result, Throwable failure) {
            if (Thread.currentThread() != owner || delivered || failure != null || result != expected) bad = true;
            delivered = true;
            callbacks++;
            if (result == Outcome.CANCELLED) cancelled++;
            if (result == Outcome.UNLOADED) unloaded++;
        }
    }

    private void run(int round) throws InterruptedException {
        long[] times = new long[TASKS];
        int passes = 0, peakIntake = 0, peakDelivery = 0;
        long total = 0;
        try (var clock = new IndependentRegions<String>(1, 4, TASKS, BUDGET, owner.getThreadGroup())) {
            for (int id = 0; id < TASKS; id++) {
                if (live != 0 && id == live) {
                    // Stage one complete batch before queuing the remaining intake.
                    clock.drain();
                    long start = System.nanoTime();
                    while (clock.stats().ready() != live || clock.stats().cells() != 0) {
                        if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(30))
                            throw new AssertionError("worker stalled " + clock.stats());
                        Thread.sleep(1);
                    }
                }
                var job = new Job(id);
                var ticket = clock.submit(job, 1);
                ticket.result().whenComplete(job::complete);
                if (job.expected == Outcome.CANCELLED && !ticket.cancel()) throw new AssertionError("cancel lost");
            }
            if (callbacks != 0 || clock.stats().pending() != TASKS) throw new AssertionError("early delivery");
            while (callbacks < TASKS) {
                int before = callbacks, intake = captures;
                long start = System.nanoTime();
                clock.drainAdaptive(true);
                long elapsed = System.nanoTime() - start;
                peakIntake = Math.max(peakIntake, captures - intake);
                peakDelivery = Math.max(peakDelivery, callbacks - before);
                if (bad || callbacks <= before || peakIntake > BUDGET / 4 || peakDelivery > BUDGET / 4
                        || clock.stats().pending() != TASKS - callbacks)
                    throw new AssertionError("incorrect progress " + clock.stats());
                times[passes++] = elapsed;
                total += elapsed;
            }
            var end = clock.stats();
            int expectedCancelled = live == 0 ? 0 : (TASKS - live) / 4;
            if (cancelled != expectedCancelled || unloaded != TASKS - live - cancelled || commits != live
                    || captures != TASKS - cancelled || callbacks != TASKS || end.pending() != 0 || end.ready() != 0
                    || end.steps() != live || end.committed() != live || end.skipped() != TASKS - live
                    || end.failed() != 0 || end.rejected() != 0) throw new AssertionError("incorrect results " + end);
        }
        Arrays.sort(times, 0, passes);
        System.out.printf(Locale.ROOT,
                "{\"round\":%d,\"warmup\":%b,\"scene\":\"%s\",\"tasks\":%d,\"budget\":%d,\"passes\":%d,"
                + "\"totalDrainNs\":%d,\"p95DrainNs\":%d,\"maxDrainNs\":%d,\"captures\":%d,\"unloaded\":%d,"
                + "\"cancelled\":%d,\"committed\":%d,\"ownerCallbacks\":%d,\"peakIntake\":%d,\"peakDelivery\":%d}%n",
                round, round < 0, live == 0 ? "unloaded" : "mixed", TASKS, BUDGET, passes, total,
                times[(95 * passes + 99) / 100 - 1], times[passes - 1], captures, unloaded, cancelled, commits, callbacks,
                peakIntake, peakDelivery);
    }

    public static void main(String[] args) throws InterruptedException {
        for (int round = -5; round < 15; round++)
            for (int i = 0; i < 2; i++) new ClockBusyProbe(((round + i) & 1) != 0).run(round);
    }
}

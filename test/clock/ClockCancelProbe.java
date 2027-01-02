package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Standalone JDK 17 probe. Both workers stay occupied until the owner delivers
 * every requested cancellation. Setup and running sparse survivors are untimed.
 * Each JSON line reports one sample, including the individual owner passes.
 */
public final class ClockCancelProbe {
    private static final int TOTAL = 8192, BUDGET = 512, WORKERS = 2;
    private record Scene(int cells, int cancellations) {}
    private final Thread owner = Thread.currentThread();
    private int callbacks, ownerCallbacks;

    private final class Job implements RegionMailbox.Work<String> {
        final RegionMailbox.Location<String> location;
        RegionTask ticket;
        Outcome outcome;
        int captures, runs, commits, deliveries;

        Job(int cell) {
            location = new RegionMailbox.Location<>("world", cell % 128 * 4, cell / 128 * 4);
        }
        @Override public RegionMailbox.Location<String> capture() {
            if (Thread.currentThread() != owner) throw new AssertionError("off-owner capture");
            captures++;
            return location;
        }
        @Override public void compute() { runs++; }
        @Override public boolean commit() {
            commits++;
            return Thread.currentThread() == owner;
        }
        void completed(Outcome result, Throwable failure) {
            outcome = result;
            deliveries++;
            callbacks++;
            if (Thread.currentThread() == owner) ownerCallbacks++;
        }
    }

    private void measure(Scene scene, int round) throws InterruptedException {
        long seed = 0x5eedL + round;
        var jobs = new ArrayList<Job>(TOTAL);
        var times = new ArrayList<Long>();
        var pending = new ArrayList<Integer>();
        var entered = new CountDownLatch(WORKERS);
        var release = new CountDownLatch(1);
        long cancelNs, drainNs = 0;
        IndependentRegions.Stats first = null, end;
        try (var clock = new IndependentRegions<String>(WORKERS, 4, TOTAL, BUDGET, owner.getThreadGroup())) {
            try {
                for (int i = 0; i < WORKERS; i++) {
                    clock.simulate(new RegionMailbox.Location<>("control", i * 40, -100), 0, n -> {
                        entered.countDown();
                        try {
                            if (!release.await(60, TimeUnit.SECONDS)) throw new AssertionError("late release");
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(e);
                        }
                        return n + 1;
                    }, 1).orElseThrow();
                }
                if (!entered.await(5, TimeUnit.SECONDS)) throw new AssertionError("workers did not start");
                for (int i = 0; i < TOTAL; i++) {
                    var job = new Job(i % scene.cells);
                    job.ticket = clock.submit(job, 1);
                    job.ticket.result().whenComplete(job::completed);
                    jobs.add(job);
                }
                for (int i = 0; i < TOTAL; i += BUDGET) clock.drain();
                var before = clock.stats();
                if (before.cells() != scene.cells + WORKERS || before.pending() != TOTAL
                        || before.running() != WORKERS || before.ready() != 0 || callbacks != 0)
                    throw new AssertionError("incomplete setup " + before);
                for (var job : jobs) if (job.captures != 1) throw new AssertionError("missing capture");
                Collections.shuffle(jobs, new Random(seed));

                long start = System.nanoTime();
                for (int i = 0; i < scene.cancellations; i++)
                    if (!jobs.get(i).ticket.cancel()) throw new AssertionError("lost cancellation " + i);
                cancelNs = System.nanoTime() - start;
                if (callbacks != 0) throw new AssertionError("inline delivery during cancel");
                while (callbacks < scene.cancellations) {
                    int previous = callbacks;
                    long t = System.nanoTime();
                    clock.drain();
                    long elapsed = System.nanoTime() - t;
                    var state = clock.stats();
                    if (first == null) first = state;
                    times.add(elapsed);
                    drainNs += elapsed;
                    pending.add(state.pending());
                    if (callbacks - previous > BUDGET || callbacks > scene.cancellations
                            || state.pending() != TOTAL - callbacks || state.running() != WORKERS
                            || state.steps() != 0 || state.committed() != 0 || times.size() > 2 * TOTAL)
                        throw new AssertionError("invalid or stalled delivery " + state);
                }
            } finally { release.countDown(); }

            long start = System.nanoTime();
            while (clock.stats().pending() != 0 || clock.stats().cells() != 0) {
                int previous = callbacks;
                clock.drain();
                if (callbacks - previous > BUDGET || System.nanoTime() - start > TimeUnit.SECONDS.toNanos(30))
                    throw new AssertionError("survivor budget or timeout " + clock.stats());
                Thread.sleep(1);
            }
            end = clock.stats();
            if (clock.residents().ticks() != WORKERS || clock.residents().failed() != 0
                    || end.failed() != 0 || end.rejected() != 0 || end.ready() != 0
                    || end.skipped() != scene.cancellations || end.committed() != TOTAL - scene.cancellations
                    || end.steps() != end.committed())
                throw new AssertionError("incorrect accounting " + end);
        }
        int cancelledCallbacks = 0, cancelledCommits = 0;
        for (int i = 0; i < TOTAL; i++) {
            Job job = jobs.get(i);
            boolean cancelled = i < scene.cancellations;
            if (cancelled) {
                cancelledCallbacks += job.deliveries;
                cancelledCommits += job.commits;
            }
            if (job.deliveries != 1 || job.captures != 1 || job.runs != (cancelled ? 0 : 1)
                    || job.commits != job.runs || job.outcome != (cancelled ? Outcome.CANCELLED : Outcome.COMMITTED))
                throw new AssertionError("wrong result at shuffled index " + i + ": " + job.outcome);
        }
        if (callbacks != TOTAL || ownerCallbacks != TOTAL) throw new AssertionError("wrong callback thread or count");
        System.out.printf(Locale.ROOT,
                "{\"round\":%d,\"warmup\":%b,\"seed\":%d,\"cells\":%d,\"tasks\":%d,\"cancellations\":%d,"
                + "\"budget\":%d,\"cancelNs\":%d,\"firstDrainNs\":%d,\"totalDrainNs\":%d,\"drainNs\":%s,"
                + "\"firstReady\":%d,\"firstPending\":%d,\"pendingByDrain\":%s,\"pendingFinal\":%d,"
                + "\"callbacks\":%d,\"ownerCallbacks\":%d,\"cancelledCallbacks\":%d,\"cancelledCommits\":%d,\"commits\":%d}%n",
                round, round < 0, seed, scene.cells, TOTAL, scene.cancellations, BUDGET, cancelNs,
                times.get(0), drainNs, times, first.ready(), first.pending(), pending, end.pending(),
                callbacks, ownerCallbacks, cancelledCallbacks, cancelledCommits, end.committed());
    }

    public static void main(String[] args) throws InterruptedException {
        var scenes = List.of(new Scene(1, TOTAL), new Scene(256, TOTAL),
                new Scene(TOTAL, TOTAL), new Scene(TOTAL, 1));
        for (int round = -5; round < 15; round++)
            for (int i = 0; i < scenes.size(); i++)
                new ClockCancelProbe().measure(scenes.get(Math.floorMod(round + i, scenes.size())), round);
    }
}

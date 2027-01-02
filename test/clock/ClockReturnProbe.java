package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.concurrent.*;

/** A cancelled step must release its slot after returning, even if the next step stalls. */
public final class ClockReturnProbe {
    private static final RegionMailbox.Location<String> CELL = new RegionMailbox.Location<>("world", 0, 0);
    private final Thread owner = Thread.currentThread();
    private volatile boolean gateFailed;

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private final class Step implements RegionMailbox.Work<String> {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release;
        Thread worker;
        volatile boolean returned;
        int captures, runs, writes;

        Step(boolean block) { release = new CountDownLatch(block ? 1 : 0); }
        @Override public RegionMailbox.Location<String> capture() {
            check(Thread.currentThread() == owner, "off-owner capture");
            captures++;
            return CELL;
        }
        @Override public void compute() {
            worker = Thread.currentThread();
            runs++;
            entered.countDown();
            try {
                if (!release.await(15, TimeUnit.SECONDS)) gateFailed = true;
            } catch (InterruptedException ex) {
                gateFailed = true;
                Thread.currentThread().interrupt();
            }
            returned = true;
        }
        @Override public boolean commit() {
            check(Thread.currentThread() == owner, "off-owner write");
            writes++;
            return true;
        }
        void awaitStart() throws InterruptedException {
            check(entered.await(5, TimeUnit.SECONDS) && worker != owner, "step did not start on worker");
        }
    }

    private void run(boolean restart) throws Exception {
        var intake = new Step(true);
        var first = new Step(true);
        var second = new Step(true);
        var replacement = new Step(false);
        var fresh = new Step(false);
        var clock = new IndependentRegions<String>(2, 4, 2, 2, owner.getThreadGroup());
        try (clock) {
            try {
                // Keep the cell busy until both submissions are captured for the same pulse.
                clock.simulate(CELL, 0, n -> { intake.compute(); return n + 1; }, 1).orElseThrow();
                intake.awaitStart();
                var a = clock.submit(first, 2);
                var b = clock.submit(second, 1);
                var delivered = a.result().thenApply(result -> {
                    check(result == Outcome.CANCELLED && Thread.currentThread() == owner, "wrong cancellation");
                    check(first.returned && !second.returned, "delivery outside the return window");
                    check(clock.stats().pending() == 1, "returned step still occupies capacity");
                    var next = clock.submit(replacement, 1);
                    check(!next.result().toCompletableFuture().isDone(), "slot unavailable in callback");
                    clock.drain();
                    check(replacement.captures == 0, "callback reentered owner intake");
                    if (!restart) return next;
                    clock.setEnabled(false);
                    check(next.result().toCompletableFuture().getNow(null) == Outcome.STOPPED
                            && b.result().toCompletableFuture().getNow(null) == Outcome.STOPPED, "stop missed work");
                    clock.setEnabled(true);
                    return clock.submit(fresh, 1);
                }).toCompletableFuture();
                clock.drain();
                check(first.captures == 1 && second.captures == 1, "incomplete intake");
                intake.release.countDown();
                first.awaitStart();
                long pulses = clock.stats().pulses();
                check(CompletableFuture.supplyAsync(a::cancel).get(5, TimeUnit.SECONDS), "cancel lost");
                clock.drain();
                check(!delivered.isDone() && !first.returned && clock.stats().pending() == 2,
                        "active step retired early");
                check(clock.submit(new Step(false), 1).result().toCompletableFuture().getNow(null)
                        == Outcome.OVERLOADED, "active slot reused early");

                first.release.countDown();
                second.awaitStart();
                check(first.returned && first.worker == second.worker && clock.stats().pulses() == pulses,
                        "steps did not share a pulse");
                clock.drain();
                check(delivered.isDone(), "returned cancellation stranded behind second step");
                RegionTask survivor = delivered.join();
                clock.drain();
                Step last = restart ? fresh : replacement;
                check(last.captures == 1 && last.runs == 0 && !second.returned, "same-cell overlap");
                second.release.countDown();
                long start = System.nanoTime();
                while (clock.stats().pending() != 0 || clock.stats().cells() != 0) {
                    clock.drain();
                    check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5), "clock did not empty");
                    Thread.sleep(1);
                }
                check(survivor.result().toCompletableFuture().getNow(null) == Outcome.COMMITTED
                        && last.runs == 1 && last.writes == 1, "lost replacement");
                check(b.result().toCompletableFuture().getNow(null) == (restart ? Outcome.STOPPED : Outcome.COMMITTED)
                        && second.runs == 1 && second.writes == (restart ? 0 : 1), "wrong second result");
                check(!restart || (replacement.captures == 0 && replacement.runs == 0 && replacement.writes == 0),
                        "stopped replacement revived");
                var state = clock.stats();
                check(!gateFailed && first.runs == 1 && first.writes == 0 && !a.cancel()
                        && state.steps() == 3 && state.committed() == (restart ? 1 : 2)
                        && state.skipped() == (restart ? 3 : 1) && state.rejected() == 1
                        && state.failed() == 0 && state.ready() == 0 && state.running() == 0,
                        "incorrect return accounting " + state);
            } finally {
                intake.release.countDown();
                first.release.countDown();
                second.release.countDown();
            }
        }
        check(clock.terminated(), "clock workers leaked");
    }

    public static void main(String[] args) throws Exception {
        new ClockReturnProbe().run(false);
        new ClockReturnProbe().run(true);
        System.out.println("PASS returned cancellation, capacity reuse and restart during owner delivery");
    }
}

package dev.regionforge.core;

import dev.regionforge.api.RegionTask.Outcome;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class ResidentReplacementTest {
    static void run(ResidentTest test) throws Exception {
        var owner = Thread.currentThread();
        var home = ResidentTest.pos("jobs", 0);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cancelled = new RegionMailbox.Promise();
        var replacement = new RegionMailbox.Promise();
        var first = cancelled.task().result().toCompletableFuture();
        var second = replacement.task().result().toCompletableFuture();
        var callbacks = new ConcurrentLinkedQueue<Thread>();
        for (var result : List.of(first, second))
            result.whenComplete((value, error) -> callbacks.add(Thread.currentThread()));
        var commits = new ArrayList<Integer>();
        try (var clock = new IndependentRegions<String>(2, 1, 1, 1, owner.getThreadGroup())) {
            try {
                var old = clock.simulate(home, 10, n -> {
                    entered.countDown();
                    ResidentTest.hold(release);
                    return 999;
                }, 1, cancelled).orElseThrow();
                test.check(entered.await(4, TimeUnit.SECONDS) && cancelled.task().cancel(), "cancel running resident");
                old.close();
                var stopped = old.snapshot();
                test.check(!first.isDone(), "cancellation bypassed owner delivery");
                cancelled.finish(Outcome.STALE);
                test.check(first.getNow(null) == Outcome.CANCELLED && !stopped.attached()
                        && stopped.ticks() == 0 && stopped.value() == 10, "cancelled resident was not retired");

                // Reuse the only slot on the busy cell, then move the replacement before its first step.
                var fresh = clock.simulate(home, 20, n -> n + 1, 1, replacement).orElseThrow();
                test.check(fresh.move(ResidentTest.pos("jobs", 8)), "replacement failed to move");
                test.until(() -> !fresh.snapshot().attached(), "replacement waited for the old worker");
                var done = fresh.snapshot();
                test.check(done.ticks() == 1 && done.value() == 21 && done.key().x() == 8 && done.failure() == null
                        && !second.isDone() && clock.residents().stale() == 0, "replacement publication or early delivery");
                replacement.deliver(() -> commits.add(done.value()));
                test.check(second.getNow(null) == Outcome.COMMITTED, "replacement did not commit before stale return");
                release.countDown();
                test.until(() -> clock.stats().cells() == 0, "replacement left a busy cell");
                cancelled.deliver(() -> commits.add(old.snapshot().value()));
                replacement.deliver(() -> commits.add(done.value()));
                test.check(commits.equals(List.of(21))
                        && List.copyOf(callbacks).equals(List.of(owner, owner)), "duplicate or off-owner delivery");
                var stats = clock.stats();
                test.check(old.snapshot() == stopped && fresh.snapshot() == done && stats.running() == 0
                        && stats.pending() == 0 && stats.ready() == 0 && stats.peak() == 2
                        && clock.residents().equals(new IndependentRegions.Residents(0, 1, 1, 1, 0, 0)),
                        "late worker changed a terminal snapshot or leaked clock state");
            } finally { release.countDown(); }
        }
    }
}

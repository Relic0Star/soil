package dev.regionforge.core;

import dev.regionforge.core.IndependentRegions.Key;
import java.util.*;
import java.util.concurrent.*;

/** Each side can reserve its partner while the middle waits for both sides. */
final class ResidentFairnessTest {
    private final ResidentTest test;
    private final List<IndependentRegions<String>.Resident<Integer>> residents = new ArrayList<>();
    private final BlockingQueue<Key<String>> started = new LinkedBlockingQueue<>();
    private volatile CountDownLatch gate = new CountDownLatch(1);

    private ResidentFairnessTest(ResidentTest test) { this.test = test; }

    static void run(ResidentTest test) throws Exception {
        new ResidentFairnessTest(test).contend(1);
        new ResidentFairnessTest(test).contend(2);
        new ResidentFairnessTest(test).fifo();
    }

    // Contiguous cells cannot alternate around a waiter. Keep their original order.
    private void fifo() throws Exception {
        try (var clock = new IndependentRegions<String>(1, 1, 4, 4, Thread.currentThread().getThreadGroup())) {
            try {
                var head = add(clock, 0, 0, 1);
                test.check(head.equals(next()), "first cell did not start");
                var order = List.of(add(clock, 0, 1, 1), add(clock, 1, 1, 1), add(clock, 1, 0, 1));
                test.until(() -> clock.timings(4).stream().anyMatch(t -> t.view().key().equals(order.get(2))
                        && t.waitingNanos() >= TimeUnit.MILLISECONDS.toNanos(60)), "last cell did not park");
                releaseStep();
                for (var expected : order) {
                    test.check(expected.equals(next()), "adjacent cell bypassed its queue");
                    releaseStep();
                }
            } finally { gate.countDown(); }
            test.until(() -> clock.stats().cells() == 0, "adjacent cells did not retire");
            test.check(clock.status().contains("clockYieldWindows=0 "), "FIFO queue delayed an unrelated cell");
        }
    }

    private Key<String> add(IndependentRegions<String> clock, int x, int z, int steps) {
        var key = new Key<>("world", x, z);
        residents.add(clock.simulate(new RegionMailbox.Location<>("world", x, z), 0, n -> {
            var release = gate;
            started.add(key);
            ResidentTest.hold(release);
            return n + 1;
        }, steps).orElseThrow());
        return key;
    }

    private Key<String> next() throws InterruptedException {
        var key = started.poll(4, TimeUnit.SECONDS);
        test.check(key != null, "no worker received the next turn");
        return key;
    }

    private void finishOverdue(IndependentRegions<String> clock, Key<String> key) throws InterruptedException {
        test.until(() -> clock.timings(6).stream().anyMatch(t -> t.view().key().equals(key)
                && t.inFlightNanos() >= TimeUnit.MILLISECONDS.toNanos(60)), "pulse never became overdue " + key);
        releaseStep();
    }

    private void releaseStep() {
        var release = gate;
        gate = new CountDownLatch(1);
        release.countDown();
    }

    private void contend(int workers) throws Exception {
        try (var clock = new IndependentRegions<String>(workers, 1, 6, 6, Thread.currentThread().getThreadGroup())) {
            var distant = gate;
            try {
                if (workers == 2) {
                    test.check(add(clock, 8, 0, 1).equals(next()), "distant worker did not start");
                    gate = new CountDownLatch(1);
                }
                var left = add(clock, -1, 0, 3);
                test.check(left.equals(next()), "left did not start");
                add(clock, -1, 1, 3);
                var middle = add(clock, 0, 0, 1);
                var right = add(clock, 1, 0, 3);
                test.check(clock.stats().conflicts() == 2, "left partner and middle did not park");
                finishOverdue(clock, left);
                test.check(right.equals(next()), "queued right did not precede the new reservation");
                add(clock, 1, 1, 3);
                finishOverdue(clock, right);

                // All four outer residents still have work at the sixth grant.
                for (int turn = 1; turn <= 6; turn++) {
                    var key = next();
                    if (middle.equals(key)) break;
                    test.check(turn < 6, "alternating reservations starved the middle " + clock.status());
                    finishOverdue(clock, key);
                }
            } finally {
                gate.countDown();
                distant.countDown();
            }
            test.until(() -> clock.stats().cells() == 0, "contending residents did not drain");
            for (var resident : residents) {
                var state = resident.snapshot();
                int expected = Math.abs(state.key().x()) == 1 ? 3 : 1;
                test.check(!state.attached() && state.failure() == null && state.ticks() == expected
                        && state.value() == expected, "lost or repeated steps " + state);
            }
            var totals = clock.residents();
            var status = clock.status();
            test.check(totals.attached() == 0 && totals.ticks() == 12 + workers && totals.stale() == 0
                    && clock.stats().running() == 0 && status.contains("clockParked=0 clockTurns=0 ")
                    && status.contains("clockYielding=0 "), "fairness state leaked " + status);
        }
    }
}

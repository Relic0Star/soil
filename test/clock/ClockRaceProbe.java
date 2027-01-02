package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Standalone Java 17 cancellation, lane reuse and stop/restart regression probe. */
public final class ClockRaceProbe {
    private static final int BUDGET = 64, CAPACITY = 256, ROUNDS = 60, REUSES = 128;
    private final Thread owner = Thread.currentThread();
    private final ThreadGroup workers = new ThreadGroup("probe-clock");
    private final IndependentRegions<String> clock = new IndependentRegions<>(4, 4, CAPACITY, BUDGET, workers);
    private final ExecutorService callers = Executors.newFixedThreadPool(4, r -> daemon(r, "probe-cancel"));
    private final List<Job> all = new ArrayList<>();
    private final AtomicInteger callbacks = new AtomicInteger(), wrongThread = new AtomicInteger();
    private final AtomicInteger steps = new AtomicInteger(), gateFailures = new AtomicInteger();
    private int ownerCallbacks, captures, writes;

    private static Thread daemon(Runnable runnable, String name) {
        var thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private final class Gate implements Runnable {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        @Override public void run() {
            entered.countDown();
            try {
                if (!release.await(30, TimeUnit.SECONDS)) gateFailures.incrementAndGet();
            } catch (InterruptedException e) {
                gateFailures.incrementAndGet();
                Thread.currentThread().interrupt();
            }
        }
        void awaitStart() throws InterruptedException {
            check(entered.await(5, TimeUnit.SECONDS), "gate did not start");
        }
    }

    private final class Job implements RegionMailbox.Work<String> {
        final int id = all.size(), count;
        final RegionMailbox.Location<String> location;
        final Runnable action;
        final RegionTask ticket;
        final AtomicInteger wins = new AtomicInteger(), runs = new AtomicInteger();
        int captured, committed, notices, computeOrder, commitOrder, callbackOrder;
        Outcome outcome;

        Job(int x, int z, int count, Runnable action) {
            this.count = count;
            this.action = action;
            location = new RegionMailbox.Location<>("world", x * 4, z * 4);
            all.add(this);
            ticket = clock.submit(this, count);
            ticket.result().whenComplete((result, failure) -> {
                outcome = result;
                notices++;
                callbackOrder = callbacks.incrementAndGet();
                if (Thread.currentThread() == owner) ownerCallbacks++;
                else wrongThread.incrementAndGet();
            });
        }
        @Override public RegionMailbox.Location<String> capture() {
            if (Thread.currentThread() != owner) wrongThread.incrementAndGet();
            captures++;
            captured++;
            return location;
        }
        @Override public void compute() {
            if (Thread.currentThread().getThreadGroup() != workers) wrongThread.incrementAndGet();
            computeOrder = steps.incrementAndGet();
            runs.incrementAndGet();
            if (action != null) action.run();
        }
        @Override public boolean commit() {
            if (Thread.currentThread() != owner) wrongThread.incrementAndGet();
            commitOrder = ++writes;
            committed++;
            return true;
        }
        void cancel() {
            if (ticket.cancel()) wins.incrementAndGet();
        }
        void expect(Outcome expected) {
            check(outcome == expected, "job " + id + " expected " + expected + ", got " + outcome);
        }
        void verify() {
            String label = "job " + id + " " + outcome;
            check(notices == 1 && outcome != null && ticket.result().toCompletableFuture().getNow(null) == outcome,
                    "missing or duplicate delivery " + label);
            check(!ticket.cancel() && wins.get() == (outcome == Outcome.CANCELLED ? 1 : 0), "cancel lost " + label);
            check(committed == (outcome == Outcome.COMMITTED ? 1 : 0), "stale or duplicate write " + label);
            check(captured <= 1 && runs.get() <= count && (runs.get() == 0 || captured == 1)
                    && (committed == 0 || runs.get() == count), "step count " + label);
        }
    }

    private void drain() {
        int before = callbacks.get(), intake = captures;
        clock.drain();
        check(callbacks.get() - before <= BUDGET && captures - intake <= BUDGET, "owner budget exceeded");
    }

    private void await(BooleanSupplier condition, String reason) throws InterruptedException {
        long start = System.nanoTime();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(8))
                throw new AssertionError(reason + " " + clock.status());
            Thread.sleep(1);
        }
    }

    private void settle() throws InterruptedException {
        await(() -> {
            drain();
            var state = clock.stats();
            return state.pending() == 0 && state.ready() == 0 && state.running() == 0 && state.cells() == 0;
        }, "clock did not empty");
    }

    private void cancelFromCaller(List<Job> jobs) throws Exception {
        int before = callbacks.get();
        callers.submit(() -> jobs.forEach(Job::cancel)).get(5, TimeUnit.SECONDS);
        check(callbacks.get() == before, "cancel delivered inline");
        for (Job job : jobs) check(job.wins.get() == 1, "cancel failed " + job.id);
    }

    private void claimedWave() throws Exception {
        var intake = new Gate();
        var head = new Gate();
        try {
            // Admission while the resident runs puts the whole batch in one subsequent pulse.
            clock.simulate(new RegionMailbox.Location<>("world", 0, 0), 0, n -> {
                intake.run();
                return n + 1;
            }, 1).orElseThrow();
            intake.awaitStart();
            var first = new Job(0, 0, 2, head);
            var cancelled = new ArrayList<Job>();
            var survivors = new ArrayList<Job>();
            for (int i = 1; i < BUDGET; i++)
                (i % 3 == 0 ? survivors : cancelled).add(new Job(0, 0, 1, null));
            drain();
            intake.release.countDown();
            head.awaitStart();
            Collections.reverse(cancelled);
            cancelFromCaller(cancelled);
            drain();
            for (Job job : cancelled) job.expect(Outcome.CANCELLED);
            cancelFromCaller(List.of(first));
            drain();
            check(first.outcome == null && clock.stats().pending() == survivors.size() + 1,
                    "running step retired before it returned");
            head.release.countDown();
            settle();
            first.expect(Outcome.CANCELLED);
            check(first.runs.get() == 1, "cancelled step repeated");
            for (Job job : cancelled) check(job.runs.get() == 0, "cancelled tail ran " + job.id);
            Job previous = null;
            for (Job job : survivors) {
                job.expect(Outcome.COMMITTED);
                if (previous != null)
                    check(previous.computeOrder < job.computeOrder && previous.commitOrder < job.commitOrder
                            && previous.callbackOrder < job.callbackOrder, "same-cell order changed " + job.id);
                previous = job;
            }
        } finally {
            intake.release.countDown();
            head.release.countDown();
        }
    }

    private void blockedLanes() throws Exception {
        var blocker = new Gate();
        try {
            var resident = clock.attach(new RegionMailbox.Location<>("world", 0, 0), 0, n -> {
                blocker.run();
                return n + 1;
            }).orElseThrow();
            blocker.awaitStart();
            for (int round = 0; round < REUSES; round++) {
                var jobs = new ArrayList<Job>();
                for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
                    if (x != 0 || z != 0) jobs.add(new Job(x, z, 1, null));
                long before = clock.stats().conflicts();
                drain();
                if (round % 2 == 0) await(() -> clock.stats().conflicts() == before + 8, "neighbours did not park");
                cancelFromCaller(jobs);
                drain();
                for (Job job : jobs) {
                    job.expect(Outcome.CANCELLED);
                    check(job.runs.get() == 0, "blocked neighbour ran " + job.id);
                }
                var state = clock.stats();
                check(state.pending() == 0 && state.cells() == 1 && state.running() == 1
                        && clock.status().contains("clockParked=0 "), "parked lane leaked " + state);
            }
            long before = clock.stats().conflicts();
            var last = new Job(1, 0, 1, null);
            drain();
            await(() -> clock.stats().conflicts() == before + 1, "replacement did not park");
            resident.close();
            blocker.release.countDown();
            settle();
            last.expect(Outcome.COMMITTED);
        } finally { blocker.release.countDown(); }
    }

    private void restart() throws Exception {
        var gate = new Gate();
        try {
            var old = new Job(0, 0, 2, gate);
            drain();
            gate.awaitStart();
            var queued = new Job(0, 0, 1, null);
            drain();
            clock.setEnabled(false);
            old.expect(Outcome.STOPPED);
            queued.expect(Outcome.STOPPED);
            clock.setEnabled(true);
            var fresh = new Job(0, 0, 1, null);
            var distant = new Job(8, 0, 1, null);
            await(() -> { drain(); return distant.outcome != null; }, "distant work blocked by old generation");
            distant.expect(Outcome.COMMITTED);
            check(fresh.runs.get() == 0, "old and new generations overlapped");
            gate.release.countDown();
            settle();
            fresh.expect(Outcome.COMMITTED);
            check(old.runs.get() == 1 && queued.runs.get() == 0, "stopped work revived");
        } finally { gate.release.countDown(); }
    }

    private void race(int round) throws Exception {
        var jobs = new ArrayList<Job>(CAPACITY);
        for (int i = 0; i < CAPACITY; i++)
            jobs.add(new Job(i % 17 - 8, i / 17 % 4 - 2, i % 5 == 0 ? 1 : 5, null));
        for (int pass = 0; pass < round % 5; pass++) drain();
        var ready = new CountDownLatch(4);
        var go = new CountDownLatch(1);
        var requests = new ArrayList<Future<?>>();
        for (int caller = 0; caller < 4; caller++) {
            int start = caller;
            requests.add(callers.submit(() -> {
                ready.countDown();
                check(go.await(5, TimeUnit.SECONDS), "owner did not release callers");
                // Each targeted ticket has two contenders, walking opposite directions.
                for (int i = start; i < CAPACITY; i += 4) {
                    if (i % 5 != 0) jobs.get(i).cancel();
                    int reverse = CAPACITY - 1 - i;
                    if (reverse % 5 != 0) jobs.get(reverse).cancel();
                }
                return null;
            }));
        }
        check(ready.await(5, TimeUnit.SECONDS), "missing canceller");
        go.countDown();
        for (int pass = 0; pass < round % 7; pass++) drain();
        boolean stop = round % 3 != 1;
        int writesBeforeStop = writes;
        if (stop) {
            clock.setEnabled(false);
            check(ownerCallbacks == all.size(), "stop left undelivered jobs in round " + round);
            clock.setEnabled(true);
        }
        for (var request : requests) request.get(5, TimeUnit.SECONDS);
        settle();
        if (stop) check(writes == writesBeforeStop, "late write after stop in round " + round);
        else for (int i = 0; i < CAPACITY; i++) {
            Job job = jobs.get(i);
            if (i % 5 == 0) job.expect(Outcome.COMMITTED);
            else check(job.outcome != Outcome.STOPPED, "spurious stop " + job.id);
        }
    }

    private void run() throws Exception {
        try (clock) {
            claimedWave();
            blockedLanes();
            restart();
            for (int round = 0; round < ROUNDS; round++) race(round);
            var state = clock.status();
            check(state.contains("clockParked=0 ") && state.contains("clockTurns=0 ")
                    && state.contains("clockYielding=0 "), "reservations leaked " + state);
        } finally {
            callers.shutdownNow();
            check(callers.awaitTermination(5, TimeUnit.SECONDS), "cancellation threads leaked");
        }
        check(clock.terminated() && clock.residents().attached() == 0 && clock.residents().failed() == 0
                && gateFailures.get() == 0, "worker leak or gate failure");
        int cancelled = 0, stopped = 0, committed = 0;
        for (Job job : all) {
            job.verify();
            switch (job.outcome) {
                case CANCELLED -> cancelled++;
                case STOPPED -> stopped++;
                case COMMITTED -> committed++;
                default -> throw new AssertionError("unexpected result " + job.outcome);
            }
        }
        var state = clock.stats();
        check(ownerCallbacks == all.size() && callbacks.get() == ownerCallbacks && wrongThread.get() == 0,
                "callback count or thread mismatch");
        check(state.failed() == 0 && state.rejected() == 0 && state.steps() == steps.get()
                && state.committed() == committed && writes == committed && state.skipped() == cancelled + stopped,
                "incorrect accounting " + state);
        System.out.printf(Locale.ROOT, "{\"rounds\":%d,\"laneReuses\":%d,\"tasks\":%d,\"cancelled\":%d,"
                + "\"stopped\":%d,\"committed\":%d,\"callbacks\":%d,\"ownerCallbacks\":%d,\"wrongThread\":%d,"
                + "\"steps\":%d,\"pending\":%d,\"ready\":%d,\"cells\":%d,\"running\":%d}%n",
                ROUNDS, REUSES, all.size(), cancelled, stopped, committed, callbacks.get(), ownerCallbacks,
                wrongThread.get(), steps.get(), state.pending(), state.ready(), state.cells(), state.running());
    }

    public static void main(String[] args) throws Exception {
        var test = new FutureTask<Void>(() -> { new ClockRaceProbe().run(); return null; });
        daemon(test, "probe-owner").start();
        test.get(90, TimeUnit.SECONDS);
    }
}

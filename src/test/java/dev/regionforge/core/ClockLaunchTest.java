package dev.regionforge.core;

import dev.regionforge.api.RegionTask.Outcome;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import static java.util.concurrent.TimeUnit.SECONDS;

/** Fault-inject the real executor. Only the harness waits for workers. */
final class ClockLaunchTest {
    private static RegionMailbox.Location<String> at(int x) {
        return new RegionMailbox.Location<>("world", x, 0);
    }
    private static final AtomicInteger checks = new AtomicInteger();
    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
        checks.incrementAndGet();
    }
    private static void await(CountDownLatch gate) {
        try { check(gate.await(8, SECONDS), "worker gate timed out"); }
        catch (InterruptedException e) { throw new AssertionError(e); }
    }

    private enum Failure { ERROR, REFUSE, CHECKED }

    // ThreadFactory declares no checked exceptions. The JVM still allows the original object through.
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> Thread raise(Throwable failure) throws T { throw (T) failure; }

    private static final class Probe implements AutoCloseable {
        final IndependentRegions<String> clock;
        final ScheduledThreadPoolExecutor pool;
        final Throwable marker;
        final AtomicInteger starts = new AtomicInteger(), denied = new AtomicInteger(), leaked = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        volatile int limit;
        Probe(int workers, int limit, Failure failure) throws Exception {
            this.limit = limit;
            marker = switch (failure) {
                case ERROR -> new InternalError("clock worker launch");
                case CHECKED -> new IOException("clock worker launch");
                case REFUSE -> null;
            };
            clock = new IndependentRegions<>(workers, 1, Math.min(workers, 2), 1, Thread.currentThread().getThreadGroup());
            var field = IndependentRegions.class.getDeclaredField("executor");
            field.setAccessible(true);
            pool = (ScheduledThreadPoolExecutor) field.get(clock);
            var original = pool.getThreadFactory();
            pool.setThreadFactory(job -> {
                if (starts.getAndUpdate(n -> n < this.limit ? n + 1 : n) < this.limit) return original.newThread(job);
                denied.incrementAndGet();
                return marker == null ? null : raise(marker);
            });
        }
        void reject(Runnable submit, int active) {
            try { submit.run(); throw new AssertionError("launch failure swallowed"); }
            catch (Throwable ex) {
                if (marker == null ? !(ex instanceof RejectedExecutionException) : ex != marker) throw ex;
            }
            var s = clock.stats();
            check(denied.get() > 0 && starts.get() == limit && pool.getCorePoolSize() == limit && pool.getPoolSize() == limit
                    && s.cells() == active && s.running() == active && clock.residents().attached() == active
                    && s.pending() == 0 && s.ready() == 0 && s.pulses() == 0 && clock.views(3).size() == active,
                    "launch left work " + clock.status());
        }
        void hold() {
            entered.countDown();
            await(release);
        }
        // Occupy both workers to ensure all earlier immediate callbacks returned before reading final state.
        void settled() throws Exception {
            var ready = new CountDownLatch(2);
            var done = new CountDownLatch(1);
            var fences = new Future<?>[2];
            try {
                for (int i = 0; i < fences.length; i++)
                    fences[i] = pool.submit(() -> { ready.countDown(); await(done); });
                await(ready);
                check(starts.get() == 2 && denied.get() == 0 && pool.getQueue().isEmpty()
                        && clock.stats().cells() == 0 && clock.residents().attached() == 0
                        && clock.residents().failed() == 0, "incomplete recovery " + clock.status());
            } finally { done.countDown(); }
            for (var fence : fences) fence.get(5, SECONDS);
        }
        public void close() {
            release.countDown();
            clock.close();
            check(leaked.get() == 0 && clock.terminated(), "rejected work ran or worker survived");
        }
    }

    private static final class Work implements RegionMailbox.Work<String> {
        final Thread owner = Thread.currentThread();
        int captures, commits;
        final AtomicInteger calls = new AtomicInteger();
        public RegionMailbox.Location<String> capture() {
            check(Thread.currentThread() == owner, "capture off owner");
            captures++;
            return at(0);
        }
        public void compute() { calls.incrementAndGet(); check(Thread.currentThread() != owner, "compute on owner"); }
        public boolean commit() { commits++; return Thread.currentThread() == owner; }
    }
    private static void rejectSubmit(Probe p, Work old, int active, boolean cancel) {
        var ticket = p.clock.submit(old, 1);
        var factory = p.pool.getThreadFactory();
        if (cancel) p.pool.setThreadFactory(job -> {
            check(ticket.cancel(), "late cancellation lost");
            return factory.newThread(job);
        });
        try { p.reject(p.clock::drain, active); }
        finally { if (cancel) p.pool.setThreadFactory(factory); }
        var result = ticket.result().toCompletableFuture();
        if (cancel) check(result.getNow(null) == Outcome.CANCELLED, "launch overrode cancellation");
        else {
            try { result.getNow(null); throw new AssertionError("lost task failure"); }
            catch (CompletionException ex) { check(ex.getCause() == p.marker, "wrong task failure"); }
        }
        var stats = p.clock.stats();
        check(stats.failed() == 1 && stats.skipped() == 0 && !ticket.cancel()
                && old.captures == 1 && old.calls.get() == 0 && old.commits == 0,
                "wrong launch accounting " + stats);
    }

    // Every other worker, if present, is held in a distant cell until the fence returns.
    private static void retrySubmit(Probe p, Work old) throws Exception {
        var fresh = new Work();
        var task = p.clock.submit(fresh, 1);
        p.clock.drain();
        p.pool.submit(() -> {}).get(5, SECONDS);
        p.clock.drain();
        var stats = p.clock.stats();
        check(task.result().toCompletableFuture().getNow(null) == Outcome.COMMITTED && fresh.captures == 1
                && fresh.calls.get() == 1 && fresh.commits == 1 && stats.pending() == 0 && stats.ready() == 0
                && stats.failed() == 1 && stats.pulses() == 1 && old.calls.get() == 0 && old.commits == 0
                && p.starts.get() == p.limit && p.pool.getCorePoolSize() == p.limit, "retry lost " + stats);
    }

    private static void first(String kind, Failure failure) throws Exception {
        try (var p = new Probe(1, 0, failure)) {
            var clock = p.clock;
            var old = new Work();
            UnaryOperator<Integer> step = n -> p.leaked.incrementAndGet();
            boolean submit = kind.equals("submit") || kind.equals("cancel");
            if (submit) rejectSubmit(p, old, 0, kind.equals("cancel"));
            else if (kind.equals("attach")) p.reject(() -> clock.attach(at(0), 0, step), 0);
            else p.reject(() -> clock.simulate(at(0), 0, step, 1), 0);
            check(p.denied.get() == 1 && p.pool.getQueue().isEmpty(), "failed launch left a queued callback");
            p.limit = 1;
            if (submit) retrySubmit(p, old);
            else {
                var fresh = clock.simulate(at(0), 40, n -> n + 2, 1).orElseThrow();
                p.pool.submit(() -> {}).get(5, SECONDS);
                check(!fresh.snapshot().attached() && fresh.snapshot().ticks() == 1 && fresh.snapshot().value() == 42,
                        "failed slot not reusable");
            }
            check(old.calls.get() == 0 && old.commits == 0 && clock.stats().pulses() == 1, "failed work replayed");
        }
    }

    private static void growth(Failure failure, boolean promise) throws Exception {
        try (var p = new Probe(3, 1, failure)) {
            var clock = p.clock;
            var permit = promise ? new RegionMailbox.Promise() : null;
            var resumed = new CountDownLatch(1);
            if (promise) {
                p.reject(() -> clock.simulate(at(8), 0, n -> p.leaked.incrementAndGet(), 1, permit), 0);
                check(permit.open() && !permit.task().result().toCompletableFuture().isDone()
                        && p.pool.getQueue().isEmpty(), "first promise bound before its second worker started");
            } else {
                var old = clock.simulate(at(0), 0, n -> {
                    if (n == 0) p.hold(); else resumed.countDown();
                    return n + 1;
                }, 2).orElseThrow();
                await(p.entered);
                var witness = p.pool.submit(() -> 42);
                p.reject(() -> clock.simulate(at(8), 0, n -> p.leaked.incrementAndGet(), 1), 1);
                check(p.pool.getQueue().size() == 1 && p.pool.getQueue().peek() == witness && !witness.isDone(),
                        "failed growth changed earlier queue");
                int refusals = p.denied.get();
                p.release.countDown();
                check(witness.get(5, SECONDS) == 42, "queued work lost");
                await(resumed);
                p.pool.submit(() -> {}).get(5, SECONDS);
                check(p.denied.get() == refusals && old.snapshot().value() == 2, "old timer did not resume");
            }
            p.denied.set(0);
            p.limit = 2;
            var fresh = clock.simulate(at(8), 40, n -> n + 2, 1, permit).orElseThrow();
            p.settled();
            check(fresh.snapshot().value() == 42 && fresh.snapshot().ticks() == 1, "rejected slot lost on retry");
            if (promise) {
                check(permit.open(), "worker delivered the promise");
                permit.finish(Outcome.COMMITTED);
                check(permit.task().result().toCompletableFuture().getNow(null) == Outcome.COMMITTED, "owner completion");
            }
        }
    }

    private static void handoff() throws Exception {
        try (var p = new Probe(3, 2, Failure.ERROR)) {
            var finished = new CountDownLatch(2);
            var a = p.clock.simulate(at(0), 0, n -> {
                if (n == 0) p.hold(); else finished.countDown();
                return n + 1;
            }, 2).orElseThrow();
            await(p.entered);
            var b = p.clock.simulate(at(1), 0, n -> { if (n == 1) finished.countDown(); return n + 1; }, 2).orElseThrow();
            p.pool.submit(() -> {}).get(5, SECONDS);
            check(p.clock.status().contains("clockParked=1 ") && b.snapshot().ticks() == 0, "waiter did not park");
            p.release.countDown();
            await(finished);
            p.settled();
            check(a.snapshot().value() == 2 && b.snapshot().value() == 2 && p.clock.stats().pulses() == 4
                    && p.clock.stats().peak() == 1 && p.clock.status().contains("clockParked=0 clockTurns=0 "),
                    "handoff lost a turn");
        }
    }

    // Cross A's deadline inside handoff, after sampling its work. B holds the only worker.
    private static void dueDuringHandoff() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var granted = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var dimension = new Object() {
            Runnable stall;
            @Override public int hashCode() {
                if (stall != null) {
                    var once = stall;
                    stall = null;
                    once.run();
                }
                return 1;
            }
        };
        try (var clock = new IndependentRegions<Object>(1, 1, 2, 1, Thread.currentThread().getThreadGroup())) {
            try {
                var a = clock.simulate(new RegionMailbox.Location<>(dimension, 0, 0), 0, n -> {
                    entered.countDown(); await(release); return n + 1;
                }, 2).orElseThrow();
                await(entered);
                clock.simulate(new RegionMailbox.Location<>(dimension, 1, 0), 0, n -> {
                    granted.countDown(); await(finish); return n + 1;
                }, 1).orElseThrow();
                var route = a.getClass().getDeclaredField("lane");
                route.setAccessible(true);
                var lane = route.get(a);
                var next = lane.getClass().getDeclaredField("next");
                next.setAccessible(true);
                // active.remove hashes A after the sample. Rebase even if setup took longer than a period.
                dimension.stall = () -> {
                    try {
                        next.setLong(lane, System.nanoTime());
                        TimeUnit.MILLISECONDS.sleep(80);
                    } catch (ReflectiveOperationException | InterruptedException e) { throw new AssertionError(e); }
                };
                release.countDown();
                await(granted);
                check(dimension.stall == null && a.snapshot().ticks() == 1 && clock.status().contains("clockParked=1 "),
                        "overdue A did not park behind B during handoff: " + clock.status());
            } finally { release.countDown(); finish.countDown(); }
        }
    }

    private static void checkedGrowthSubmit() throws Exception {
        try (var p = new Probe(2, 1, Failure.CHECKED)) {
            p.clock.simulate(at(8), 0, n -> { p.hold(); return n + 1; }, 1).orElseThrow();
            await(p.entered);
            var witness = p.pool.submit(() -> 42);
            var old = new Work();
            rejectSubmit(p, old, 1, false);
            check(p.pool.getQueue().size() == 1 && p.pool.getQueue().peek() == witness && !witness.isDone(),
                    "failed submit disturbed earlier work");
            p.limit = 2;
            retrySubmit(p, old);
            check(witness.get(5, SECONDS) == 42, "earlier work lost on retry");
        }
    }

    private static void inherited() throws Exception {
        var copies = new AtomicInteger();
        var local = new InheritableThreadLocal<String>() {
            @Override protected String childValue(String parent) { copies.incrementAndGet(); return parent; }
        };
        local.set("owner");
        try (var p = new Probe(1, 1, Failure.ERROR)) {
            var group = Thread.currentThread().getThreadGroup();
            var control = new WorkerThreads("control", group).newThread(() -> {});
            control.start();
            control.join(5000);
            check(!control.isAlive() && copies.getAndSet(0) == 1, "ordinary inheritance control failed");
            var fresh = p.clock.simulate(at(0), 0, n -> local.get() == null ? 1 : -1, 1).orElseThrow();
            p.pool.submit(() -> {}).get(5, SECONDS);
            check(copies.get() == 0 && fresh.snapshot().value() == 1 && "owner".equals(local.get()),
                    "clock inherited owner state or invoked childValue");
        } finally { local.remove(); }
    }

    static int run() throws Exception {
        int before = checks.get();
        for (var failure : Failure.values()) {
            if (failure != Failure.REFUSE)
                for (var kind : new String[]{"attach", "simulate", "submit", "cancel"}) first(kind, failure);
            growth(failure, false);
            growth(failure, true);
        }
        checkedGrowthSubmit();
        handoff();
        dueDuringHandoff();
        inherited();
        int count = checks.get() - before;
        System.out.println("PASS " + count + " clock worker launch, rollback, retry, handoff and inheritance checks");
        return count;
    }
}

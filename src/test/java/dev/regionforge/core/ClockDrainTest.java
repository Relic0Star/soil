package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.*;

/** The owner does not wait for a worker in a drain. Wait only in this harness. */
final class ClockDrainTest {
    private final Thread owner = Thread.currentThread();
    private int checks;
    private void check(boolean ok, String reason) {
        if (!ok || Thread.currentThread() != owner) throw new AssertionError(reason);
        checks++;
    }
    private static class Job implements RegionMailbox.Work<String> {
        @Override public RegionMailbox.Location<String> capture() {
            return new RegionMailbox.Location<>("main", 0, 0);
        }
        @Override public void compute() {}
        @Override public boolean commit() { return true; }
    }
    private IndependentRegions<String> clock(int budget) {
        return new IndependentRegions<>(2, 4, 32, budget, owner.getThreadGroup());
    }
    private void ready(IndependentRegions<String> clock, int count) throws InterruptedException {
        long start = System.nanoTime();
        while (clock.stats().ready() < count && System.nanoTime()-start < TimeUnit.SECONDS.toNanos(4))
            Thread.sleep(1);
        check(clock.stats().ready() == count, "ready count " + count);
    }
    private void outcome(RegionTask ticket, Outcome expected) {
        var stage = ticket.result().toCompletableFuture();
        check(stage.isDone() && stage.join() == expected, "expected " + expected);
        check(!ticket.cancel(), "ticket reopened");
    }
    private Throwable failed(RegionTask ticket) {
        var stage = ticket.result().toCompletableFuture();
        check(stage.isCompletedExceptionally(), "abandoned ticket");
        try { stage.join(); throw new AssertionError("missing failure"); }
        catch (CompletionException ex) { return ex.getCause(); }
    }
    private void reentry() throws InterruptedException {
        try (var clock = clock(1)) {
            var events = new ArrayList<String>();
            var added = new ArrayList<RegionTask>();
            Runnable submit = () -> {
                added.add(clock.submit(new Job() {
                    @Override public RegionMailbox.Location<String> capture() {
                        events.add("later"); return super.capture();
                    }
                }, 1));
                clock.drain();
            };
            var first = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    events.add("capture"); submit.run(); return super.capture();
                }
                @Override public boolean commit() {
                    events.add("commit"); submit.run(); return true;
                }
            }, 1);
            first.result().whenComplete((v,e) -> { events.add("done"); submit.run(); });
            clock.drain();
            check(events.equals(List.of("capture")), "recursive intake " + events);
            ready(clock, 1);
            clock.drain();
            outcome(first, Outcome.COMMITTED);
            check(events.equals(List.of("capture","commit","done","later")), "reentered owner " + events);
            check(added.size() == 3 && clock.stats().pending() == 3, "intake budget");
            for (int i = 0; i < 3; i++) {
                ready(clock, 1);
                clock.drain();
                outcome(added.get(i), Outcome.COMMITTED);
                check(clock.stats().pending() == 2-i, "completion budget");
            }
            check(clock.stats().committed() == 4 && events.size() == 6, "callback count");
        }
    }
    private void capacityAtDelivery() throws InterruptedException {
        try (var clock = new IndependentRegions<String>(1, 4, 1, 1, owner.getThreadGroup())) {
            var next = new ArrayList<RegionTask>();
            var first = clock.submit(new Job() {
                @Override public boolean commit() {
                    check(clock.stats().pending() == 0, "claimed commit still in queue");
                    next.add(clock.submit(new Job(), 1));
                    return true;
                }
            }, 1);
            first.result().thenRun(() -> next.add(clock.submit(new Job(), 1)));
            clock.drain();
            ready(clock, 1);
            clock.drain();
            outcome(first, Outcome.COMMITTED);
            check(next.size() == 2 && clock.stats().pending() == 1, "slot handed out twice");
            outcome(next.get(1), Outcome.OVERLOADED);
            clock.drain();
            ready(clock, 1);
            clock.drain();
            outcome(next.get(0), Outcome.COMMITTED);
        }
    }
    private void mixedCompletions() throws InterruptedException {
        try (var clock = clock(3)) {
            var first = clock.submit(new Job(), 1);
            var second = clock.submit(new Job(), 1);
            clock.drain();
            ready(clock, 2);
            var unloaded = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() { return null; }
            }, 1);
            var cancelled = clock.submit(new Job(), 1);
            check(cancelled.cancel(), "cancel during intake");
            var marker = new IllegalStateException("capture failed");
            var bad = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() { throw marker; }
            }, 1);
            clock.drain();
            outcome(first, Outcome.COMMITTED);
            outcome(second, Outcome.COMMITTED);
            outcome(unloaded, Outcome.UNLOADED);
            check(!cancelled.result().toCompletableFuture().isDone() && !bad.result().toCompletableFuture().isDone(),
                    "intake exceeded the remaining completion budget");
            check(clock.stats().pending() == 2 && clock.stats().ready() == 2, "deferred completions lost");
            clock.drain();
            outcome(cancelled, Outcome.CANCELLED);
            check(failed(bad) == marker, "deferred failure changed");
            var stats = clock.stats();
            check(stats.pending() == 0 && stats.failed() == 1 && stats.skipped() == 2 && stats.steps() == 2,
                    "deferred completion accounting");
        }
    }
    private void pressuredDrain() throws InterruptedException {
        try (var clock = clock(4)) {
            var first = clock.submit(new Job(), 1);
            var second = clock.submit(new Job(), 1);
            clock.drain();
            ready(clock, 2);
            var captures = new ArrayList<String>();
            var unloaded = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    captures.add("unloaded"); return null;
                }
            }, 1);
            var cancelled = clock.submit(new Job(), 1);
            check(cancelled.cancel(), "cancel before pressured intake");
            var marker = new IllegalStateException("pressured capture");
            var bad = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    captures.add("failed"); throw marker;
                }
            }, 1);
            var worker = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    captures.add("worker"); return super.capture();
                }
            }, 1);
            var later = new ArrayList<RegionTask>();
            worker.result().thenRun(() -> {
                later.add(clock.submit(new Job() {
                    @Override public RegionMailbox.Location<String> capture() {
                        captures.add("later"); return super.capture();
                    }
                }, 1));
                clock.drainAdaptive(false);
                clock.drain();
            });

            clock.drainAdaptive(true);
            outcome(first, Outcome.COMMITTED);
            check((" " + clock.status() + " ").contains(" clockLastLimit=1 "), "pressure limit hidden");
            check(captures.equals(List.of("unloaded")) && clock.stats().ready() == 2
                    && clock.stats().pending() == 5, "pressure did not limit both cohorts");
            clock.drainAdaptive(true);
            outcome(second, Outcome.COMMITTED);
            check(captures.size() == 1 && clock.stats().ready() == 2, "cancel bypassed pressured budget");
            clock.drainAdaptive(true);
            outcome(unloaded, Outcome.UNLOADED);
            check(captures.equals(List.of("unloaded", "failed")) && clock.stats().ready() == 2,
                    "pressured capture starved or delivered twice");
            clock.drainAdaptive(true);
            outcome(cancelled, Outcome.CANCELLED);
            ready(clock, 2);
            clock.drainAdaptive(true);
            check(failed(bad) == marker && clock.stats().ready() == 1, "lost deferred failure");
            clock.drainAdaptive(true);
            outcome(worker, Outcome.COMMITTED);
            check(later.size() == 1 && captures.equals(List.of("unloaded", "failed", "worker")),
                    "listener extended pressured intake");
            clock.drainAdaptive(true);
            ready(clock, 1);
            clock.drainAdaptive(true);
            outcome(later.get(0), Outcome.COMMITTED);
            var stats = clock.stats();
            check(stats.pending() == 0 && stats.committed() == 4 && stats.skipped() == 2
                    && stats.failed() == 1, "mixed work stalled under pressure");
        }
    }
    private void restartDuringAdaptiveDelivery() throws InterruptedException {
        try (var clock = clock(3)) {
            var first = clock.submit(new Job(), 1);
            var oldReady = clock.submit(new Job(), 1);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var remote = new RegionMailbox.Location<>("main", 48, 0);
            var running = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() { return remote; }
                @Override public void compute() { hold(entered, release); }
            }, 2);
            var fresh = new ArrayList<RegionTask>();
            try {
                clock.drain();
                ready(clock, 2);
                check(entered.await(4, TimeUnit.SECONDS), "old worker did not start");
                var captures = new ArrayList<Integer>();
                var stale = clock.submit(new Job() {
                    @Override public RegionMailbox.Location<String> capture() {
                        captures.add(-1); return super.capture();
                    }
                }, 1);
                first.result().thenRun(() -> {
                    clock.setEnabled(false);
                    clock.setEnabled(true);
                    for (int i = 0; i < 3; i++) {
                        int id = i;
                        fresh.add(clock.submit(new Job() {
                            @Override public RegionMailbox.Location<String> capture() {
                                captures.add(id); return remote;
                            }
                        }, 1));
                    }
                    clock.drainAdaptive(false);
                });
                clock.drainAdaptive(true);
                outcome(first, Outcome.COMMITTED);
                outcome(oldReady, Outcome.STOPPED);
                outcome(running, Outcome.STOPPED);
                outcome(stale, Outcome.STOPPED);
                check(captures.isEmpty() && fresh.size() == 3 && clock.stats().pending() == 3,
                        "restart crossed the adaptive drain boundary");
                check((" " + clock.status() + " ").contains(" clockQuota=3 "), "restart kept a reduced quota");
                clock.drainAdaptive(false);
                check((" " + clock.status() + " ").contains(" clockLastLimit=3 "), "wrong initial intake limit");
                // A legitimate time yield (including a GC pause) can split a
                // cohort. Each nonempty pass must still advance it in order.
                for (int pass = 1; pass < 3 && captures.size() < 3; pass++) {
                    int before = captures.size();
                    clock.drainAdaptive(false);
                    if (captures.size() == before) throw new AssertionError("empty fresh intake pass");
                }
                check(captures.equals(List.of(0, 1, 2)), "fresh intake stalled or changed order");
            } finally { release.countDown(); }
            ready(clock, 3);
            for (int pass = 0; pass < 3 && clock.stats().pending() != 0; pass++)
                clock.drainAdaptive(false);
            for (var task : fresh) outcome(task, Outcome.COMMITTED);
            check(clock.stats().pending() == 0 && clock.stats().steps() == 6, "stale generation resumed");
        }
    }
    private void invalidTarget() throws InterruptedException {
        try (var clock = clock(4)) {
            var bad = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    return new RegionMailbox.Location<>(null, 0, 0);
                }
            }, 1);
            var other = clock.submit(new Job(), 1);
            clock.drain();
            check(failed(bad) instanceof NullPointerException, "invalid dimension");
            ready(clock, 1);
            clock.drain();
            outcome(other, Outcome.COMMITTED);
            check(clock.stats().failed() == 1 && clock.stats().pending() == 0, "bad target leaked");
        }
    }
    private void fatal(boolean commitPhase) throws InterruptedException {
        try (var clock = clock(4)) {
            var marker = new InternalError("test owner failure");
            var order = new ArrayList<String>();
            var bad = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    if (!commitPhase) throw marker;
                    return super.capture();
                }
                @Override public boolean commit() { throw marker; }
            }, 1);
            var old = clock.submit(new Job() {
                @Override public boolean commit() { order.add("old"); return true; }
            }, 1);
            if (commitPhase) { clock.drain(); ready(clock, 2); }
            var incoming = clock.submit(new Job() {
                @Override public boolean commit() { order.add("new"); return true; }
            }, 1);
            try { clock.drain(); throw new AssertionError("swallowed fatal callback"); }
            catch (InternalError actual) { check(actual == marker, "wrong error"); }
            check(failed(bad) == marker, "failure identity");
            check(clock.stats().pending() == 2 && !old.result().toCompletableFuture().isDone()
                    && !incoming.result().toCompletableFuture().isDone(), "other tasks lost");
            clock.drain();
            ready(clock, commitPhase ? 1 : 2);
            clock.drain();
            outcome(old, Outcome.COMMITTED);
            outcome(incoming, Outcome.COMMITTED);
            check(order.equals(List.of("old", "new")), "lost FIFO following failure");
            var stats = clock.stats();
            check(stats.pending() == 0 && stats.failed() == 1 && stats.committed() == 2,
                    "failure accounting");
        }
    }
    private void cancelledAndQueued() throws InterruptedException {
        try (var clock = clock(2)) {
            var order = new ArrayList<Integer>();
            var tickets = new ArrayList<RegionTask>();
            var marker = new InternalError("stop first intake");
            var failure = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() { throw marker; }
            }, 1);
            for (int i=0; i<3; i++) {
                int id = i;
                tickets.add(clock.submit(new Job() {
                    @Override public RegionMailbox.Location<String> capture() {
                        order.add(id); return super.capture();
                    }
                }, 1));
            }
            check(tickets.get(1).cancel(), "cancel waiting entry");
            failure.result().whenComplete((v,e) -> {
                tickets.add(clock.submit(new Job() {
                    @Override public RegionMailbox.Location<String> capture() {
                        order.add(3); return super.capture();
                    }
                }, 1));
                clock.drain();
            });
            try { clock.drain(); throw new AssertionError("suppressed fatal error"); }
            catch (InternalError e) { check(e == marker, "wrong capture error"); }
            check(failed(failure) == marker && order.isEmpty(), "reentered during fatal delivery");
            check(tickets.size()==4 && clock.stats().pending()==4, "lost pending work");
            clock.drain();
            check(order.equals(List.of(0)), "cancelled callback ran or new callback overtook old work");
            outcome(tickets.get(1), Outcome.CANCELLED);
            ready(clock, 1);
            clock.drain();
            check(order.equals(List.of(0,2,3)), "restored suffix order");
            ready(clock, 2);
            clock.drain();
            for (int i : new int[]{0,2,3}) outcome(tickets.get(i), Outcome.COMMITTED);
            check(clock.stats().pending()==0 && clock.stats().failed()==1 && clock.stats().skipped()==1,
                    "recovered accounting");
        }
    }
    private void stopOnFailure() {
        try (var clock = clock(2)) {
            var marker = new InternalError("shutdown listener");
            var bad = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() { throw marker; }
            }, 1);
            var skipped = clock.submit(new Job(), 1);
            bad.result().whenComplete((v,e) -> {
                clock.setEnabled(false);
                clock.setEnabled(true);
            });
            try { clock.drain(); throw new AssertionError("suppressed failure"); }
            catch (InternalError e) { check(e == marker, "shutdown error changed"); }
            check(failed(bad) == marker, "wrong fatal value");
            outcome(skipped, Outcome.STOPPED);
            clock.drain();
            check(clock.stats().pending()==0 && clock.stats().cells()==0 && clock.stats().steps()==0,
                    "stop restored work from a retired generation");
        }
    }
    private void cancelledCaptureFailure() throws InterruptedException {
        try (var clock = new IndependentRegions<String>(1, 4, 1, 1, owner.getThreadGroup())) {
            var marker = new InternalError("cancelled capture");
            var ticket = new RegionTask[1];
            ticket[0] = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    check(ticket[0].cancel(), "capture cancellation lost");
                    throw marker;
                }
            }, 1);
            try { clock.drain(); throw new AssertionError("cancel hid capture failure"); }
            catch (InternalError ex) { check(ex == marker, "different capture failure"); }
            outcome(ticket[0], Outcome.CANCELLED);
            check(clock.stats().pending() == 0 && clock.stats().failed() == 1, "failed capture retained capacity");
            var next = clock.submit(new Job(), 1);
            clock.drain();
            ready(clock, 1);
            clock.drain();
            outcome(next, Outcome.COMMITTED);
        }
    }
    private void restartBeforeFailure(boolean commit) throws InterruptedException {
        try (var clock = new IndependentRegions<String>(2, 4, 2, 2, owner.getThreadGroup())) {
            var marker = new InternalError("owner restart");
            var events = new ArrayList<String>();
            var next = new RegionTask[1];
            var bad = clock.submit(new Job() {
                private InternalError restart() {
                    clock.setEnabled(false);
                    clock.setEnabled(true);
                    next[0] = clock.submit(new Job() {
                        @Override public boolean commit() { events.add("new"); return true; }
                    }, 1);
                    return marker;
                }
                @Override public RegionMailbox.Location<String> capture() {
                    if (!commit) throw restart();
                    return super.capture();
                }
                @Override public boolean commit() { throw restart(); }
            }, 1);
            if (commit) { clock.drain(); ready(clock, 1); }
            var sibling = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    events.add("old"); return super.capture();
                }
            }, 1);
            try { clock.drain(); throw new AssertionError("suppressed owner failure"); }
            catch (InternalError ex) { check(ex == marker, "different owner failure"); }
            // Only commit has claimed the result before the callback stops its generation.
            if (commit) check(failed(bad) == marker, "claimed failure lost");
            else outcome(bad, Outcome.STOPPED);
            outcome(sibling, Outcome.STOPPED);
            check(events.isEmpty() && clock.stats().pending() == 1, "old intake restored");
            clock.drain();
            ready(clock, 1);
            clock.drain();
            outcome(next[0], Outcome.COMMITTED);
            var s = clock.stats();
            check(events.equals(List.of("new")) && s.pending() == 0 && s.ready() == 0 && s.committed() == 1
                    && s.failed() == (commit ? 1 : 0) && s.skipped() == (commit ? 1 : 2), "restart accounting");
        }
    }
    private void stopDuringCapture() throws InterruptedException {
        try (var clock = clock(4)) {
            var events = new ArrayList<String>();
            var later = new ArrayList<RegionTask>();
            var withdrawn = new RegionTask[1];
            var first = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    check(withdrawn[0].cancel(), "cancel during capture");
                    clock.setEnabled(false);
                    clock.setEnabled(true);
                    later.add(clock.submit(new Job() {
                        @Override public RegionMailbox.Location<String> capture() {
                            events.add("later");return super.capture();
                        }
                        @Override public boolean commit() { events.add("commit"); return true; }
                    }, 1));
                    clock.drain();
                    return super.capture();
                }
            }, 1);
            var second = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    events.add("stale");return super.capture();
                }
            }, 1);
            withdrawn[0] = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    events.add("withdrawn");return super.capture();
                }
            }, 1);
            clock.drain();
            outcome(withdrawn[0], Outcome.CANCELLED);
            outcome(first, Outcome.STOPPED);
            outcome(second, Outcome.STOPPED);
            check(events.isEmpty() && later.size() == 1 && clock.stats().pending() == 1
                    && clock.stats().ready() == 0, "generation crossed a drain");
            clock.drain();
            ready(clock, 1);
            clock.drain();
            outcome(later.get(0), Outcome.COMMITTED);
            clock.drain(); // Another owner pass must not replay either generation.
            var s = clock.stats();
            check(events.equals(List.of("later", "commit")) && s.steps() == 1 && s.committed() == 1
                    && s.skipped() == 3 && s.failed() == 0 && s.rejected() == 0
                    && s.pending() == 0 && s.ready() == 0, "restart accounting " + s + " " + events);
        }
    }
    private void cancelledBehindNeighbour() throws InterruptedException {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var clock = new IndependentRegions<String>(2,4,4,2,owner.getThreadGroup())) {
            try {
                var blocker = clock.attach(new RegionMailbox.Location<>("main",0,0),0,n -> {
                    entered.countDown();
                    try { release.await(8,TimeUnit.SECONDS); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                    return n+1;
                }).orElseThrow();
                check(entered.await(4,TimeUnit.SECONDS),"neighbour did not start");
                var queued = new ArrayList<RegionTask>();
                var callbacks = new ArrayList<Thread>();
                for (int i=0;i<4;i++) {
                    var task = clock.submit(new Job() {
                        @Override public RegionMailbox.Location<String> capture() {
                            return new RegionMailbox.Location<>("main",4,0);
                        }
                        @Override public void compute() { throw new AssertionError("cancelled work began"); }
                    },1);
                    task.result().thenRun(() -> callbacks.add(Thread.currentThread()));
                    queued.add(task);
                }
                clock.drain();
                clock.drain();
                long start = System.nanoTime();
                while (clock.stats().conflicts()==0 && System.nanoTime()-start < TimeUnit.SECONDS.toNanos(4))
                    Thread.sleep(1);
                check(clock.stats().conflicts()>0 && clock.stats().pending()==4,"adjacent lane did not park");
                var cancel = new Thread(() -> queued.forEach(RegionTask::cancel));
                cancel.start();
                cancel.join();
                check(callbacks.isEmpty(),"canceller ran owner callbacks");
                clock.drain();
                check(callbacks.size()==2 && clock.stats().pending()==2 && clock.stats().ready()==2,
                        "queued cancellations depended on blocked neighbour or exceeded budget");
                check(clock.stats().cells()==1,"empty parked lane retained");
                var distant = clock.submit(new Job() {
                    @Override public RegionMailbox.Location<String> capture() {
                        return new RegionMailbox.Location<>("main",48,0);
                    }
                },1);
                clock.drain();
                for (var task : queued) outcome(task,Outcome.CANCELLED);
                check(callbacks.size()==4 && callbacks.stream().allMatch(t -> t==owner),"wrong delivery thread");
                ready(clock,1);
                clock.drain();
                outcome(distant,Outcome.COMMITTED);
                check(clock.stats().steps()==1 && clock.stats().pending()==0,"blocked distant work");
                blocker.close();
            } finally { release.countDown(); }
        }
    }
    private static void hold(CountDownLatch entered, CountDownLatch release) {
        entered.countDown();
        try {
            if (!release.await(12, TimeUnit.SECONDS)) throw new AssertionError("clock gate timed out");
        } catch (InterruptedException ex) { throw new AssertionError(ex); }
    }
    private void cancelledDuringWave() throws InterruptedException {
        var occupied = new CountDownLatch(1);
        var admit = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var returned = new CountDownLatch(1);
        try (var clock = new IndependentRegions<String>(2, 4, 3, 3, owner.getThreadGroup())) {
            try {
                // Keep this cell busy until all three jobs are queued for the same pulse.
                clock.simulate(new RegionMailbox.Location<>("main", 0, 0), 0, n -> {
                    hold(occupied, admit); return n + 1;
                }, 1).orElseThrow();
                check(occupied.await(4, TimeUnit.SECONDS), "cell did not start");
                var first = clock.submit(new Job() {
                    @Override public void compute() {
                        hold(started, release);
                        returned.countDown();
                    }
                }, 2);
                var callbacks = new ConcurrentLinkedQueue<Thread>();
                var ranCancelled = new CountDownLatch(1);
                var tail = new ArrayList<RegionTask>();
                for (int i = 0; i < 2; i++) {
                    var task = clock.submit(new Job() {
                        @Override public void compute() { ranCancelled.countDown(); }
                        @Override public boolean commit() { ranCancelled.countDown(); return true; }
                    }, 1);
                    task.result().thenRun(() -> callbacks.add(Thread.currentThread()));
                    tail.add(task);
                }
                clock.drain();
                admit.countDown();
                check(started.await(4, TimeUnit.SECONDS), "first step did not start");
                for (var task : tail) check(task.cancel(), "cancel unstarted step");
                check(callbacks.isEmpty(), "cancellation bypassed owner drain");
                clock.drain();
                for (var task : tail) outcome(task, Outcome.CANCELLED);
                check(callbacks.size() == 2 && callbacks.stream().allMatch(t -> t == owner),
                        "wrong cancellation delivery");
                check(clock.stats().pending() == 1 && !first.result().toCompletableFuture().isDone(),
                        "active step released early");

                check(first.cancel(), "cancel active step");
                var neighbour = clock.submit(new Job() {
                    @Override public RegionMailbox.Location<String> capture() {
                        return new RegionMailbox.Location<>("main", 4, 0);
                    }
                    @Override public void compute() {
                        if (returned.getCount() != 0) throw new AssertionError("overlapping neighbour");
                    }
                }, 1);
                var distant = clock.submit(new Job() {
                    @Override public RegionMailbox.Location<String> capture() {
                        return new RegionMailbox.Location<>("main", 48, 0);
                    }
                }, 1);
                outcome(clock.submit(new Job(), 1), Outcome.OVERLOADED);
                clock.drain();
                ready(clock, 1);
                clock.drain();
                outcome(distant, Outcome.COMMITTED);
                check(clock.stats().pending() == 2 && returned.getCount() == 1
                        && !first.result().toCompletableFuture().isDone(), "lost active reservation");
                release.countDown();
                ready(clock, 2);
                clock.drain();
                outcome(first, Outcome.CANCELLED);
                outcome(neighbour, Outcome.COMMITTED);
                check(ranCancelled.getCount() == 1, "cancelled work ran");
                var stats = clock.stats();
                check(callbacks.size() == 2 && stats.pending() == 0 && stats.ready() == 0
                        && stats.steps() == 3 && stats.skipped() == 3 && stats.committed() == 2,
                        "late work or duplicate cancellation");
            } finally { admit.countDown(); release.countDown(); }
        }
    }
    private void cancelledBeforeSecondBlocker() throws InterruptedException {
        var occupied = new CountDownLatch(1);
        var admit = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var second = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        try (var clock = new IndependentRegions<String>(2, 4, 2, 2, owner.getThreadGroup())) {
            try {
                // Put both jobs in one wave so returning from the first cannot finish the wave.
                clock.simulate(new RegionMailbox.Location<>("main", 0, 0), 0, n -> {
                    hold(occupied, admit); return n + 1;
                }, 1).orElseThrow();
                check(occupied.await(4, TimeUnit.SECONDS), "cell did not start");
                var a = clock.submit(new Job() {
                    @Override public void compute() { hold(started, release); }
                    @Override public boolean commit() { throw new AssertionError("cancelled step committed"); }
                }, 1);
                var callbacks = new ConcurrentLinkedQueue<Thread>();
                a.result().thenRun(() -> callbacks.add(Thread.currentThread()));
                var b = clock.submit(new Job() {
                    @Override public void compute() { hold(second, finish); }
                }, 1);
                clock.drain();
                admit.countDown();
                check(started.await(4, TimeUnit.SECONDS) && a.cancel(), "first step not cancelled");
                clock.drain();
                check(clock.stats().pending() == 2 && callbacks.isEmpty(), "running step released early");
                release.countDown();
                check(second.await(4, TimeUnit.SECONDS), "second step did not start");
                clock.drain();
                check(clock.stats().pending() == 1 && !b.result().toCompletableFuture().isDone(),
                        "cancelled capacity held behind second step");
                outcome(a, Outcome.CANCELLED);
                check(callbacks.size() == 1 && callbacks.peek() == owner, "wrong owner or cancellation count");
                var c = clock.submit(new Job(), 1);
                check(clock.stats().pending() == 2 && c.cancel(), "cancelled capacity not reusable");
                clock.drain();
                outcome(c, Outcome.CANCELLED);
                finish.countDown();
                ready(clock, 1);
                clock.drain();
                outcome(b, Outcome.COMMITTED);
                var stats = clock.stats();
                check(stats.pending() == 0 && stats.skipped() == 2 && stats.committed() == 1
                        && callbacks.size() == 1, "duplicate cancellation or unfinished wave");
            } finally { admit.countDown(); release.countDown(); finish.countDown(); }
        }
    }
    private void slowOwner(boolean pressured) throws InterruptedException {
        try (var clock = clock(8)) {
            var order = new ArrayList<Integer>();
            var first = clock.submit(new Job() {
                @Override public boolean commit() {
                    order.add(0);
                    // Guarantee that the first callback alone consumed the time
                    // budget. No upper bound on wall-clock speed is assumed.
                    long begin = System.nanoTime();
                    while (System.nanoTime() - begin < 4_000_000L) Thread.onSpinWait();
                    return true;
                }
            }, 1);
            for (int i = 1; i <= 3; i++) {
                int id = i;
                clock.submit(new Job() {
                    @Override public boolean commit() { order.add(id); return true; }
                }, 1);
            }
            clock.drain();
            ready(clock, 4);
            for (int i = 4; i < 8; i++) {
                int id = i;
                clock.submit(new Job() {
                    @Override public RegionMailbox.Location<String> capture() { order.add(id); return null; }
                }, 1);
            }
            clock.drainAdaptive(pressured);
            check((" " + clock.status() + " ").contains(" clockLastLimit=" + (pressured ? 2 : 8) + " "),
                    "pressure must leave room for cheap work while bounding slow callbacks");
            outcome(first, Outcome.COMMITTED);
            check(order.equals(List.of(0, 4)), "slow completion did not yield fairly to one intake");
            check(clock.stats().pending() == 7 && clock.stats().ready() == 4, "lost deferred work");
            clock.drain();
            check(order.equals(List.of(0, 4, 1, 2, 3, 5, 6, 7)) && clock.stats().pending() == 0,
                    "deferred cohorts changed order");
        }
    }
    private void promises() {
        var p = new RegionMailbox.Promise();
        var ran = new ArrayList<String>();
        p.deliver(() -> {
            p.finish(Outcome.STOPPED);
            p.fail(new IllegalStateException("too late"));
            p.deliver(() -> ran.add("duplicate"));
            ran.add("once");
        });
        outcome(p.task(), Outcome.COMMITTED);
        check(ran.equals(List.of("once")), "result replaced inside effect");
        var q = new RegionMailbox.Promise();
        var fatal = new InternalError("test failure");
        try { q.deliver(() -> { throw fatal; }); throw new AssertionError("swallowed error"); }
        catch (InternalError actual) { check(actual == fatal, "wrong error"); }
        check(failed(q.task()) == fatal, "incomplete fatal promise");
        var r = new RegionMailbox.Promise();
        check(r.task().cancel(), "cancel ticket");
        r.deliver(() -> ran.add("late"));
        outcome(r.task(), Outcome.CANCELLED);
        check(ran.size() == 1, "commit after cancel");
    }
    int run() throws InterruptedException {
        reentry();
        capacityAtDelivery();
        mixedCompletions();
        pressuredDrain();
        slowOwner(false);
        slowOwner(true);
        restartDuringAdaptiveDelivery();
        invalidTarget();
        fatal(false);
        fatal(true);
        cancelledAndQueued();
        cancelledBehindNeighbour();
        cancelledDuringWave();
        cancelledBeforeSecondBlocker();
        stopOnFailure();
        cancelledCaptureFailure();
        restartBeforeFailure(false);
        restartBeforeFailure(true);
        stopDuringCapture();
        promises();
        System.out.println("PASS clock intake and completion budgets, owner failure, shutdown and delivery");
        return checks;
    }
    public static void main(String[] args) throws Exception { System.out.println("checks " + new ClockDrainTest().run()); }
}

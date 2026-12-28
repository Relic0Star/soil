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
    private void stopDuringCapture() throws InterruptedException {
        try (var clock = clock(4)) {
            var events = new ArrayList<String>();
            var later = new ArrayList<RegionTask>();
            var first = clock.submit(new Job() {
                @Override public RegionMailbox.Location<String> capture() {
                    clock.setEnabled(false);
                    clock.setEnabled(true);
                    later.add(clock.submit(new Job() {
                        @Override public RegionMailbox.Location<String> capture() {
                            events.add("later");return super.capture();
                        }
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
            clock.drain();
            outcome(first, Outcome.STOPPED);
            outcome(second, Outcome.STOPPED);
            check(events.isEmpty() && later.size() == 1, "generation crossed a drain");
            clock.drain();
            ready(clock, 1);
            clock.drain();
            outcome(later.get(0), Outcome.COMMITTED);
            check(events.equals(List.of("later")) && clock.stats().steps() == 1, "revived work");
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
        invalidTarget();
        fatal(false);
        fatal(true);
        cancelledAndQueued();
        stopOnFailure();
        stopDuringCapture();
        promises();
        System.out.println("PASS clock intake and completion budgets, owner failure, shutdown and delivery");
        return checks;
    }
    public static void main(String[] args) throws Exception { System.out.println("checks " + new ClockDrainTest().run()); }
}

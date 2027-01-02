package dev.regionforge.core;

import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/** No Minecraft classes. Hold a real worker, never the server owner or scheduler monitor. */
final class ResidentTest {
    private int count;
    void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        count++;
    }
    void until(BooleanSupplier ok, String why) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!ok.getAsBoolean() && System.nanoTime() < end) Thread.sleep(3);
        check(ok.getAsBoolean(), why);
    }
    static void hold(CountDownLatch release) {
        try {
            if (!release.await(8, TimeUnit.SECONDS)) throw new AssertionError("test latch leaked");
        } catch (InterruptedException e) { throw new AssertionError(e); }
    }
    static RegionMailbox.Location<String> pos(String dim, int x) {
        return new RegionMailbox.Location<>(dim, x, -1);
    }

    int run() throws Exception {
        isolated();
        blockedTurn();
        for (var action : Handoff.values()) overdueHandoff(action);
        for (int workers : new int[]{1, 2}) reboundTurn(workers);
        parkOnAdmission();
        cancelParkedAdmission();
        migrateIntoCancelledWaiter();
        dormantMigration(null);
        dormantMigration(new RegionMailbox.Promise());
        for (int workers : new int[]{1, 2}) {
            quickMigration(workers, null);
            quickMigration(workers, new RegionMailbox.Promise());
        }
        cancelDormantMigration();
        dormantReservation();
        earlierMigration();
        cellTimings();
        parkedMigration();
        shortHalo();
        for (var action : Turn.values()) alternatingBlockers(action);
        alternate();
        contestedGrid();
        migrate();
        lifecycle();
        stopDuringWave();
        cancelDuringDelay();
        cancelAfterMigration(true);
        cancelAfterMigration(false);
        ResidentReplacementTest.run(this);
        ResidentFairnessTest.run(this);
        stationary();
        changeMembership();
        finalPublication();
        migrationStorm();
        finite();
        cooking();
        System.out.println("PASS cancellation without owner polling, shutdown inside a wave, finite simulations, pause and resume, persistent 20 Hz region residents, alternating blockers, bounded turn expiry, ABA migration, lifecycle, 12,000 moves and 5,000 campfires");
        return count;
    }

    private static RegionMailbox.Work<String> job(Runnable compute, AtomicInteger commits) {
        return new RegionMailbox.Work<>() {
            public RegionMailbox.Location<String> capture() { return pos("world", 0); }
            public void compute() { compute.run(); }
            public boolean commit() { commits.incrementAndGet(); return true; }
        };
    }

    // Force both entries into a single wave. A synchronous listener for the
    // first STOPPED result leaves time for the worker to reach the second.
    private void stopDuringWave() throws Exception {
        var busy = new CountDownLatch(1);
        var admit = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var late = new AtomicInteger();
        var commits = new AtomicInteger();
        try (var clock = new IndependentRegions<String>(1, 4, 4, 4, Thread.currentThread().getThreadGroup())) {
            try {
                clock.simulate(pos("other", 12), 0, x -> {
                    busy.countDown(); hold(admit); return x + 1;
                }, 1).orElseThrow();
                check(busy.await(4, TimeUnit.SECONDS), "worker not occupied");
                var first = clock.submit(job(() -> { started.countDown(); hold(finish); }, commits), 3);
                var second = clock.submit(job(late::incrementAndGet, commits), 3);
                var cancelled = clock.submit(job(late::incrementAndGet, commits), 2);
                check(cancelled.cancel(), "pre-stop cancellation");
                clock.drain();
                admit.countDown();
                check(started.await(4, TimeUnit.SECONDS), "first entry not running");
                var observed = first.result().thenApply(outcome -> {
                    finish.countDown();
                    try { until(() -> clock.stats().running() == 0, "worker blocked by listener"); }
                    catch (InterruptedException ex) { throw new AssertionError(ex); }
                    return outcome;
                });
                clock.setEnabled(false);
                check(observed.toCompletableFuture().join() == Outcome.STOPPED, "first outcome");
                check(second.result().toCompletableFuture().join() == Outcome.STOPPED, "second outcome");
                check(cancelled.result().toCompletableFuture().join() == Outcome.CANCELLED, "cancel lost");
                check(late.get() == 0, "unstarted work ran during STOPPED callback");
                check(clock.stats().steps() == 1 && clock.stats().pending() == 0
                        && clock.stats().skipped() == 3 && commits.get() == 0, "stop accounting");
                clock.setEnabled(true);
                var fresh = clock.submit(job(late::incrementAndGet, commits), 1);
                clock.drain();
                until(() -> clock.stats().ready() == 1, "new wave stalled");
                clock.drain();
                check(fresh.result().toCompletableFuture().join() == Outcome.COMMITTED
                        && late.get() == 1 && commits.get() == 1, "old wave escaped after resume");
            } finally { admit.countDown(); finish.countDown(); }
        }
    }

    // Inspect the actual strong reference. A GC timeout would make this race flaky.
    private static boolean references(Object binding, Object resident) throws ReflectiveOperationException {
        for (var field : binding.getClass().getDeclaredFields()) {
            field.setAccessible(true);
            if (field.get(binding) == resident) return true;
        }
        return false;
    }

    // Edits made by the owner while the first member is computing must
    // invalidate future rosters without mutating a roster in flight.
    private void changeMembership() throws Exception {
        check(IndependentRegions.Resident.class.getDeclaredMethod("advance", long.class).getReturnType() == void.class,
                "CampfirePulseMixin requires advance(J)V");
        var started = new CountDownLatch(1);
        var second = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var releaseSecond = new CountDownLatch(1);
        var events = new ConcurrentLinkedQueue<String>();
        var here = pos("world", 4);
        try (var clock = new IndependentRegions<String>(1, 4, 8, 1, Thread.currentThread().getThreadGroup())) {
            try {
                var leader = clock.simulate(here, 0, x -> {
                    events.add("L" + x);
                    if (x == 0) { started.countDown(); hold(releaseFirst); }
                    if (x == 1) { second.countDown(); hold(releaseSecond); }
                    return x + 1;
                }, 4).orElseThrow();
                check(started.await(4, TimeUnit.SECONDS), "initial roster");
                var moving = clock.simulate(here, 0, x -> { events.add("M" + x); return x + 1; }, 1).orElseThrow();
                var leaving = clock.attach(here, 0, x -> { events.add("removed"); return x; }).orElseThrow();
                var fixed = clock.simulate(here, 0, x -> { events.add("F" + x); return x + 1; }, 3).orElseThrow();
                releaseFirst.countDown();
                check(second.await(4, TimeUnit.SECONDS), "second roster");
                var field = leaving.getClass().getDeclaredField("binding");
                field.setAccessible(true);
                var retired = field.get(leaving);
                var transferred = field.get(moving);
                check(references(retired, leaving) && references(transferred, moving), "missing live roster member");
                leaving.close();
                moving.pause();
                var added = clock.simulate(here, 0, x -> { events.add("A" + x); return x + 1; }, 2).orElseThrow();
                check(moving.move(here), "same-cell rebind");
                check(!references(retired, leaving) && !references(transferred, moving)
                        && references(field.get(moving), moving), "blocked roster retained a detached resident");
                releaseSecond.countDown();
                until(() -> clock.residents().attached() == 0 && clock.stats().cells() == 0, "retire final roster");
                check(leader.snapshot().ticks() == 4 && moving.snapshot().ticks() == 1 && fixed.snapshot().ticks() == 3
                        && added.snapshot().ticks() == 2 && leaving.snapshot().ticks() == 0, "roster membership");
                check(List.copyOf(events).equals(List.of("L0", "L1", "F0", "L2", "F1", "A0", "M0",
                        "L3", "F2", "A1")), "unexpected resident order " + events);
            } finally { releaseFirst.countDown(); releaseSecond.countDown(); }
        }
    }

    // A lock-free observer must never see the final value still attached.
    private void finalPublication() throws Exception {
        final int count = 2048;
        var entered = new CountDownLatch(1);
        var permit = new CountDownLatch(1);
        var cursor = new AtomicInteger();
        var results = new ArrayList<IndependentRegions<String>.Resident<Integer>>(count);
        var home = pos("one", -4);
        try (var clock = new IndependentRegions<String>(1, 4, count + 1, 1, Thread.currentThread().getThreadGroup())) {
            try {
                clock.simulate(home, 0, x -> {
                    entered.countDown(); hold(permit); return x + 1;
                }, 1).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "publication gate");
                for (int i = 0; i < count; i++) {
                    int slot = i;
                    results.add(clock.simulate(home, i, x -> { cursor.set(slot); return x + 1; }, 1).orElseThrow());
                }
                permit.countDown();
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                boolean torn = false;
                while (System.nanoTime() < end) {
                    int slot = cursor.get();
                    var result = results.get(slot).snapshot();
                    if (result.attached() && result.ticks() != 0) { torn = true; break; }
                    if (slot == count - 1 && !result.attached()) break;
                    Thread.onSpinWait();
                }
                check(!torn, "one-step result was published before retirement");
                for (int i = 0; i < count; i++) {
                    var result = results.get(i).snapshot();
                    check(!result.attached() && result.ticks() == 1 && result.generation() == 2
                            && result.value() == i + 1 && result.failure() == null, "missing terminal state");
                }
            } finally { permit.countDown(); }
        }
    }

    // Let the owner remain idle while a same-cell control advances. Cancelling
    // from a producer must fence further work before the next owner poll.
    private void cancelDuringDelay() throws Exception {
        var home = pos("jobs", -5);
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var never = new AtomicInteger();
        var p = new RegionMailbox.Promise();
        var q = new RegionMailbox.Promise();
        var owner = Thread.currentThread();
        var callback = new AtomicReference<Thread>();
        p.task().result().thenAccept(ignored -> callback.set(Thread.currentThread()));
        try (var clock = new IndependentRegions<String>(1, 4, 4, 1, owner.getThreadGroup())) {
            try {
                var active = clock.simulate(home, 10, n -> {
                    calls.incrementAndGet(); started.countDown(); hold(resume); return n + 1;
                }, 12, p).orElseThrow();
                check(started.await(4, TimeUnit.SECONDS), "in-flight step");
                var queued = clock.simulate(home, 20, n -> { never.incrementAndGet(); return n + 1; }, 3, q).orElseThrow();
                var witness = clock.simulate(home, 0, n -> n + 1, 4).orElseThrow();
                var producer = new FutureTask<Boolean>(() -> p.task().cancel() && !p.task().cancel() && q.task().cancel());
                new Thread(producer, "cancel-producer").start();
                check(producer.get(4, TimeUnit.SECONDS), "cancel was not claimed once");
                resume.countDown();
                until(() -> !witness.snapshot().attached(), "control stalled after cancel");
                check(calls.get() == 1 && never.get() == 0, "cancelled work kept running without owner polling");
                check(!active.snapshot().attached() && active.snapshot().value() == 10
                        && active.snapshot().ticks() == 0 && active.snapshot().failure() == null, "late value published");
                check(!queued.snapshot().attached() && queued.snapshot().ticks() == 0
                        && clock.residents().attached() == 0 && clock.residents().ticks() == 4, "cancelled slot retained");
                check(callback.get() == null, "worker delivered a completion");
                p.finish(Outcome.STALE);
                q.finish(Outcome.STOPPED);
                check(callback.get() == owner && p.task().result().toCompletableFuture().join() == Outcome.CANCELLED
                        && q.task().result().toCompletableFuture().join() == Outcome.CANCELLED, "lost cancellation");
            } finally { resume.countDown(); }
        }
    }

    // The old step and a neighbour both hold their cells. A sibling parks the destination.
    private void cancelDormantMigration() throws Exception {
        var entered = new CountDownLatch(2);
        var source = new CountDownLatch(1);
        var neighbour = new CountDownLatch(1);
        var promise = new RegionMailbox.Promise();
        var result = promise.task().result().toCompletableFuture();
        var calls = new AtomicInteger();
        try (var clock = new IndependentRegions<String>(3, 1, 3, 3, Thread.currentThread().getThreadGroup())) {
            try {
                var moving = clock.simulate(pos("jobs", 0), 10, n -> {
                    calls.incrementAndGet(); entered.countDown(); hold(source); return 999;
                }, 1, promise).orElseThrow();
                clock.simulate(pos("jobs", 9), 0, n -> {
                    entered.countDown(); hold(neighbour); return n + 1;
                }, 1).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "cancellation gates did not start");
                check(moving.move(pos("jobs", 8)), "cancellable migration rejected");
                var sibling = clock.simulate(pos("jobs", 8), 0, n -> n + 1, 1).orElseThrow();
                until(() -> timing(clock, 8).parked(), "sibling missed its neighbour");
                check(promise.task().cancel(), "dormant cancellation rejected");
                until(() -> !moving.snapshot().attached(), "cancellation waited for a turn or owner poll");
                var waiting = timing(clock, 8);
                check(waiting.parked() && waiting.samples() == 0 && waiting.view().queued() == 1
                        && clock.stats().running() == 2 && clock.stats().pulses() == 0 && clock.stats().conflicts() == 1
                        && clock.residents().attached() == 2 && !result.isDone(), "cancellation consumed the sibling's turn");
                neighbour.countDown();
                until(() -> sibling.snapshot().ticks() == 1 && clock.stats().running() == 1, "sibling stranded");
                source.countDown();
                until(() -> clock.stats().cells() == 0, "cancelled source did not drain");
                check(calls.get() == 1 && moving.snapshot().ticks() == 0 && moving.snapshot().value() == 10
                        && clock.residents().stale() == 1 && clock.stats().pulses() == 3 && !result.isDone(),
                        "stale source published after cancellation");
                promise.finish(Outcome.STALE);
                check(result.getNow(null) == Outcome.CANCELLED, "lost dormant cancellation");
            } finally { source.countDown(); neighbour.countDown(); }
        }
    }

    // Either worker can observe cancellation while the other is still blocked.
    private void cancelAfterMigration(boolean sourceFirst) throws Exception {
        var entered = new CountDownLatch(2);
        var source = new CountDownLatch(1);
        var destination = new CountDownLatch(1);
        var there = pos("jobs", 8);
        var calls = new AtomicInteger();
        var promise = new RegionMailbox.Promise();
        var result = promise.task().result().toCompletableFuture();
        var callback = new AtomicReference<Thread>();
        result.thenAccept(ignored -> callback.set(Thread.currentThread()));
        try (var clock = new IndependentRegions<String>(2, 1, 2, 2, Thread.currentThread().getThreadGroup())) {
            try {
                var moving = clock.simulate(pos("jobs", 0), 10, n -> {
                    calls.incrementAndGet(); entered.countDown(); hold(source); return 999;
                }, 1, promise).orElseThrow();
                var witness = clock.simulate(there, 0, n -> {
                    if (n == 0) { entered.countDown(); hold(destination); }
                    return n + 1;
                }, 2).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "migration gates did not start");
                check(moving.move(there) && promise.task().cancel(), "cancel after migration");
                if (sourceFirst) {
                    source.countDown();
                    until(() -> clock.residents().stale() == 1, "source did not return");
                } else {
                    destination.countDown();
                    // Its first roster predates the move. Wait for the whole second roster.
                    until(() -> clock.stats().pulses() >= 2, "destination did not revisit the resident");
                }
                var stopped = moving.snapshot();
                check(clock.residents().stale() == (sourceFirst ? 1 : 0), "source gate released out of order");
                check(!stopped.attached() && stopped.ticks() == 0 && stopped.value() == 10 && stopped.failure() == null,
                        sourceFirst ? "stale return retained cancelled resident" : "destination ignored cancellation");
                check(clock.residents().attached() == (sourceFirst ? 1 : 0), "cancelled slot retained");
                var fresh = clock.simulate(pos("jobs", 16), 0, n -> n + 1, 1).orElseThrow();
                until(() -> fresh.snapshot().ticks() == 1, "cancelled slot not reusable");
                source.countDown();
                destination.countDown();
                until(() -> clock.stats().cells() == 0, "migration gates did not retire");
                check(moving.snapshot() == stopped && calls.get() == 1 && clock.residents().stale() == 1
                        && witness.snapshot().ticks() == 2, "late source result or duplicate step");
                check(!result.isDone(), "worker delivered a migrated cancellation");
                promise.finish(Outcome.STALE);
                check(result.getNow(null) == Outcome.CANCELLED && callback.get() == Thread.currentThread(),
                        "migrated cancellation missed owner delivery");
            } finally { source.countDown(); destination.countDown(); }
        }
    }

    private void stationary() {
        var point = pos("west", -8);
        var edge = pos(new String("west"), -5);
        try (var clock = new IndependentRegions<String>(1, 4, 4, 1, Thread.currentThread().getThreadGroup())) {
            var job = clock.attach(point, 1, n -> n + 1).orElseThrow();
            for (int i = 0; i < 1000; i++) check(!job.move(edge), "same-cell drift");
            check(job.snapshot().generation() == 1 && clock.residents().migrations() == 0, "changed stationary route");
            job.pause();
            check(job.move(edge) && !job.move(point), "paused binding not restored");
            check(job.move(pos("west", -9)) && !job.move(pos("west", -12)), "negative boundary");
            check(job.move(pos("east", -12)), "same coordinates in another dimension");
            check(job.move(new RegionMailbox.Location<>("east", -12, 0)), "Z boundary");
            check(clock.residents().migrations() == 4, "migration count");
            job.close();
            check(!job.move(point), "closed job rebound");
        }
    }

    private void finite() throws Exception {
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var active = new AtomicInteger();
        var overlap = new AtomicBoolean();
        var owner = Thread.currentThread();
        var here = pos("source",-7);
        var there = pos("other",912);
        try (var clock = new IndependentRegions<String>(4, 8, 3, 3, owner.getThreadGroup())) {
            for (int n : new int[]{-1,0,IndependentRegions.MAX_STEPS+1}) {
                boolean invalid=false;
                try { clock.simulate(here, 0, x->x+1, n); }
                catch (IllegalArgumentException ok) { invalid=true; }
                check(invalid, "invalid finite length");
            }
            var finite = clock.simulate(here, "v", text -> {
                if (owner == Thread.currentThread() || active.incrementAndGet()!=1) overlap.set(true);
                try {
                    if (calls.incrementAndGet()==1) { started.countDown(); hold(release); }
                    return text+"x";
                } finally { active.decrementAndGet(); }
            }, 4).orElseThrow();
            check(started.await(4,TimeUnit.SECONDS),"first step not dispatched");
            finite.pause();
            long generation = finite.snapshot().generation();
            finite.pause();
            check(finite.snapshot().generation()==generation,"duplicate pause");
            check(finite.move(here),"same-cell resume");
            check(finite.move(there),"cross-dimensional finite step");
            var other=clock.simulate(pos("other", -130),2,n->n*2,4).orElseThrow();
            until(()->!other.snapshot().attached(),"independent finite cell");
            check(other.snapshot().value()==32&&other.snapshot().ticks()==4,"finite result");
            check(calls.get()==1&&finite.snapshot().ticks()==0,"ran through blocked generation");
            finite.pause();
            release.countDown();
            until(()->clock.residents().stale()==1,"in-flight publication not fenced");
            check(finite.snapshot().attached()&&finite.snapshot().value().equals("v"),"paused state changed");
            check(finite.move(here),"resume after stale step");
            until(()->!finite.snapshot().attached(),"finite step never detached");
            check(!finite.move(there),"resurrected a finished simulation");
            check(!overlap.get()&&active.get()==0,"parallel entry into one resident");
            check(finite.snapshot().value().equals("vxxxx")&&finite.snapshot().ticks()==4
                    &&calls.get()==5&&finite.snapshot().failure()==null,"incorrect finite step count");
            var failed=clock.simulate(there,1,n->{throw new IllegalStateException("expected");},4).orElseThrow();
            until(()->!failed.snapshot().attached(),"failure did not retire");
            check(failed.snapshot().failure() instanceof IllegalStateException&&failed.snapshot().ticks()==0,
                    "lost worker failure");
            var closed=clock.simulate(here,1,n->n+1,IndependentRegions.MAX_STEPS).orElseThrow();
            closed.pause();
            clock.setEnabled(false);
            check(!closed.snapshot().attached()&&clock.residents().attached()==0,"paused slot leaked");
            var promise=new RegionMailbox.Promise();
            check(promise.task().cancel(),"cancellation rejected");
            promise.fail(new IllegalArgumentException());
            check(promise.task().result().toCompletableFuture().join()==dev.regionforge.api.RegionTask.Outcome.CANCELLED,
                    "failure overwrote cancellation");
            var error=new RegionMailbox.Promise();
            error.fail(new IllegalArgumentException());
            check(error.task().result().toCompletableFuture().isCompletedExceptionally(),"lost exception");
        } finally { release.countDown(); }
    }

    private void cooking() {
        Random random=new Random(26);
        for(int round=0;round<5000;round++) {
            int[] p=new int[4],t=new int[4];
            int mask=1+random.nextInt(15);
            int limit=600;
            for(int slot=0;slot<4;slot++) {
                p[slot]=random.nextInt(100);
                t[slot]=p[slot]+2+random.nextInt(780);
                if ((mask & 1<<slot)!=0) limit=Math.min(limit,t[slot]-p[slot]-1);
            }
            var v=CampfireCycle.begin(p,t,mask);
            check(v!=null && v.remaining()==limit && v.steps()==0,"room before completion");
            check(!v.handoffDue(limit+1L),"worker lead skipped owner steps");
            int[] original=p.clone();
            Arrays.fill(p,-1);
            for (int i=0;i<limit+4;i++) v=v.advance();
            check(v.remaining()==0 && v.steps()==limit && v.advance()==v,"completion boundary");
            check(!v.handoffDue(limit) && v.handoffDue(limit+1L) && v.handoffDue(limit+5L),
                    "native visit needs the next regional pulse");
            for(int i=0;i<4;i++) {
                int expected=original[i]+((mask&1<<i)==0?0:limit);
                check(v.value(i)==expected && expected<t[i],"slot identity, independent counters and no output");
            }
        }
        int[] one={2,0,0,0};
        var tied=CampfireCycle.begin(new int[]{598,598,0,0},new int[]{600,600,0,0},3).advance();
        check(tied.a()==599 && tied.b()==599 && !tied.handoffDue(1) && tied.handoffDue(2),"tied recipe handoff");
        for(int t : new int[]{Integer.MIN_VALUE,-1,0,1,2,3})
            check(CampfireCycle.begin(one,new int[]{t,0,0,0},1)==null,"invalid progress");
        check(CampfireCycle.begin(one,new int[4],0)==null,"empty campfire");
        check(CampfireCycle.begin(one,new int[4],16)==null,"invalid mask");
        check(CampfireCycle.begin(new int[3],one,1)==null,"malformed progress");
    }

    // Hold a cell through several other deadlines. A neighbour should
    // register one conflict and sleep until release, even on a busy host.
    private void blockedTurn() throws Exception {
        var gate = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var order = new ConcurrentLinkedQueue<String>();
        try (var pool = new IndependentRegions<String>(4,1,64,32,Thread.currentThread().getThreadGroup())) {
            try {
                var slow = pool.simulate(pos("w",0),0,n->{
                    if(n==0){ entered.countDown();hold(gate); }
                    order.add("slow"+n);return n+1;
                },2).orElseThrow();
                check(entered.await(2,TimeUnit.SECONDS),"gate not entered");
                var next = pool.simulate(pos("w",1),0,n->{order.add("next");return n+1;},1).orElseThrow();
                until(()->pool.stats().conflicts()>0,"arrival did not encounter running neighbour");
                var other = pool.simulate(pos("w",8),0,n->n+1,5).orElseThrow();
                until(()->!other.snapshot().attached(),"unrelated cell stalled");
                check(next.snapshot().ticks()==0 && order.isEmpty(),"execution before release");
                long blocked = pool.stats().conflicts();
                check(blocked==1,"one continuously blocked neighbour registered "+blocked+" conflicts while waiting");
                gate.countDown();
                until(()->!slow.snapshot().attached()&&!next.snapshot().attached(),"handover did not finish");
                check(List.copyOf(order).equals(List.of("slow0","next","slow1")),"overdue repeat overtook neighbour "+order);
                until(()->pool.stats().cells()==0,"retired lanes leaked");
            } finally { gate.countDown(); }
        }
    }

    private enum Handoff { COMPLETE, CLOSE_A, CLOSE_C, STOP_REBIND }

    // With the sole worker inside B, A cannot rely on another wakeup to notice the conflict.
    private void overdueHandoff(Handoff action) throws Exception {
        var enteredA = new CountDownLatch(1);
        var releaseA = new CountDownLatch(1);
        var enteredB = new CountDownLatch(1);
        var releaseB = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var callsC = new AtomicInteger();
        try (var clock = new IndependentRegions<String>(1, 1, 3, 3, Thread.currentThread().getThreadGroup())) {
            try {
                var a = clock.simulate(pos("world", 0), 0, n -> {
                    calls.incrementAndGet();
                    if (n == 0) { enteredA.countDown(); hold(releaseA); }
                    return n + 1;
                }, 2).orElseThrow();
                check(enteredA.await(4, TimeUnit.SECONDS), "first A pulse did not start");
                var b = clock.simulate(pos("world", 1), 0, n -> {
                    enteredB.countDown(); hold(releaseB); return n + 1;
                }, 1).orElseThrow();
                check(timing(clock, 1).parked() && clock.stats().conflicts() == 1, "B did not park behind A");
                var c = action == Handoff.CLOSE_C || action == Handoff.STOP_REBIND ? clock.simulate(pos("world", -1), 0,
                        n -> callsC.incrementAndGet(), 1).orElseThrow() : null;
                if (c != null) check(timing(clock, -1).parked(), "C did not park behind A");
                int conflicts = c == null ? 2 : 3;
                until(() -> timing(clock, 0).inFlightNanos() >= TimeUnit.MILLISECONDS.toNanos(60), "A never became overdue");
                releaseA.countDown();
                check(enteredB.await(4, TimeUnit.SECONDS), "B did not receive the handoff");
                check(calls.get() == 1 && a.snapshot().ticks() == 1 && timing(clock, 0).parked()
                        && clock.stats().conflicts() == conflicts, "overdue A was not parked while B held the only worker");
                if (c != null) {
                    check(clock.status().contains("clockParked=1 clockTurns=1 clockHandoffs=2 "), "C was not reserved");
                    if (action == Handoff.STOP_REBIND) {
                        clock.setEnabled(false);
                        var stoppedB = b.snapshot();
                        check(!a.snapshot().attached() && a.snapshot().ticks() == 1
                                && !stoppedB.attached() && stoppedB.ticks() == 0
                                && !c.snapshot().attached() && c.snapshot().ticks() == 0
                                && clock.status().contains("clockParked=0 clockTurns=0 "), "stop retained an old turn");
                        clock.setEnabled(true);
                        // Queue C first. B still holds the sole worker and must grant A before C can run.
                        var order = new ConcurrentLinkedQueue<String>();
                        var freshC = clock.simulate(pos("world", -1), 0, n -> {
                            order.add("C"); return n + 1;
                        }, 1).orElseThrow();
                        var freshA = clock.simulate(pos("world", 0), 0, n -> {
                            order.add("A"); return n + 1;
                        }, 1).orElseThrow();
                        check(order.isEmpty() && timing(clock, 0).parked() && !timing(clock, -1).parked()
                                && clock.status().contains("clockParked=1 clockTurns=0 "), "rebind inherited an old turn");
                        releaseB.countDown();
                        until(() -> clock.stats().cells() == 0, "rebound neighbours did not drain");
                        check(List.copyOf(order).equals(List.of("A", "C")) && freshA.snapshot().ticks() == 1
                                && freshC.snapshot().ticks() == 1 && calls.get() == 1 && callsC.get() == 0
                                && b.snapshot() == stoppedB, "stopped work escaped or fresh handoff was lost");
                        check(clock.residents().equals(new IndependentRegions.Residents(0, 3, 0, 1, 0, 0))
                                && clock.status().contains("clockParked=0 clockTurns=0 ")
                                && clock.status().contains("clockYielding=0 "), "rebound handoff leaked state");
                        return;
                    }
                    c.close();
                    check(clock.stats().cells() == 2 && timing(clock, 0).parked()
                            && clock.status().contains("clockParked=1 clockTurns=0 "), "closing C did not leave A behind B");
                } else if (action == Handoff.CLOSE_A) {
                    a.close();
                    check(clock.stats().cells() == 1 && clock.status().contains("clockParked=0 "),
                            "closing A left a waiter behind B");
                }
                releaseB.countDown();
                until(() -> clock.stats().cells() == 0, "overdue handoff did not retire");
                int expected = action == Handoff.CLOSE_A ? 1 : 2;
                int handoffs = c == null ? expected : 3;
                check(calls.get() == expected && a.snapshot().ticks() == expected && b.snapshot().ticks() == 1
                        && callsC.get() == 0 && (c == null || c.snapshot().ticks() == 0)
                        && clock.residents().attached() == 0 && clock.stats().conflicts() == conflicts
                        && clock.status().contains("clockParked=0 clockTurns=0 clockHandoffs=" + handoffs + " "),
                        "overdue handoff lost or repeated work, or leaked a turn");
            } finally { releaseA.countDown(); releaseB.countDown(); }
        }
    }

    // Old A still occupies its worker when the new A arrives. B receives the first
    // handoff. New A must be in B's queue before a later diagonal neighbour C.
    private void reboundTurn(int workers) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var busy = new CountDownLatch(workers - 1);
        var free = new CountDownLatch(1);
        var enteredB = new CountDownLatch(1);
        var releaseB = new CountDownLatch(1);
        var order = new ConcurrentLinkedQueue<String>();
        var home = pos("world", 0);
        try (var clock = new IndependentRegions<String>(workers, 1, 4, 4, Thread.currentThread().getThreadGroup())) {
            try {
                var old = clock.simulate(home, 0, n -> {
                    entered.countDown(); hold(release); return n + 1;
                }, 1).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "old A did not start");
                clock.setEnabled(false);
                clock.setEnabled(true);
                if (workers == 2) clock.simulate(pos("other", 0), 0, n -> {
                    busy.countDown(); hold(free); return n + 1;
                }, 1).orElseThrow();
                check(busy.await(4, TimeUnit.SECONDS), "second worker did not start");
                var fresh = clock.simulate(home, 10, n -> {
                    order.add("A"); return n + 1;
                }, 1).orElseThrow();
                clock.simulate(pos("world", 1), 0, n -> {
                    order.add("B"); enteredB.countDown(); hold(releaseB); return n + 1;
                }, 1).orElseThrow();
                check(clock.status().contains("clockParked=1 clockTurns=0 "), "B did not park behind old A");
                release.countDown();
                check(enteredB.await(4, TimeUnit.SECONDS), "B did not receive the first handoff");
                clock.simulate(new RegionMailbox.Location<>("world", 0, 0), 0, n -> {
                    order.add("C"); return n + 1;
                }, 1).orElseThrow();
                check(clock.status().contains("clockParked=2 clockTurns=0 "), "rebound A missed its place before C");
                releaseB.countDown();
                until(() -> clock.stats().cells() == workers - 1, "new generation did not drain");
                check(List.copyOf(order).equals(List.of("B", "A", "C")), "late arrival overtook rebound A");
                check(!old.snapshot().attached() && old.snapshot().ticks() == 0 && fresh.snapshot().value() == 11
                        && clock.residents().stale() == 1 && clock.status().contains("clockParked=0 clockTurns=0 "),
                        "stale publication or retained turn");
            } finally { release.countDown(); releaseB.countDown(); free.countDown(); }
        }
    }

    private void parkOnAdmission() throws Exception {
        var entered = new CountDownLatch(2);
        var releaseNear = new CountDownLatch(1);
        var releaseFar = new CountDownLatch(1);
        var observed = new ConcurrentLinkedQueue<Long>();
        var commits = new AtomicInteger();
        try (var clock = new IndependentRegions<String>(2, 1, 4, 4, Thread.currentThread().getThreadGroup())) {
            try {
                var near = clock.simulate(pos("world", -1), 0, n -> {
                    entered.countDown(); hold(releaseNear); return n + 1;
                }, 1).orElseThrow();
                var far = clock.simulate(pos("world", 8), 0, n -> {
                    entered.countDown(); hold(releaseFar); return n + 1;
                }, 1).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "both clock workers must be occupied");
                var task = clock.submit(job(() -> observed.add(near.snapshot().ticks()), commits), 1);
                clock.drain();
                check(clock.stats().running() == 2 && clock.stats().conflicts() == 1 && clock.status().contains("clockParked=1 "),
                        "adjacent task did not park on admission while both workers were busy");
                releaseFar.countDown();
                until(() -> !far.snapshot().attached() && clock.stats().running() == 1, "distant clock did not finish");
                check(observed.isEmpty() && clock.stats().conflicts() == 1 && clock.status().contains("clockParked=1 "),
                        "unrelated release woke neighbour");
                releaseNear.countDown();
                until(() -> clock.stats().ready() == 1, "parked task never completed");
                clock.drain();
                until(() -> clock.stats().cells() == 0, "clock lanes did not retire");
                check(task.result().toCompletableFuture().get(4, TimeUnit.SECONDS) == Outcome.COMMITTED
                        && List.copyOf(observed).equals(List.of(1L)) && commits.get() == 1, "overlap or repeated work");
                check(clock.stats().pending() == 0 && clock.residents().attached() == 0 && clock.residents().ticks() == 2
                        && clock.stats().conflicts() == 1 && clock.status().contains("clockParked=0 clockTurns=0 clockHandoffs=1 "),
                        "parked task leaked scheduler state or retried");
            } finally { releaseNear.countDown(); releaseFar.countDown(); }
        }
    }

    private void cancelParkedAdmission() throws Exception {
        var entered = new CountDownLatch(2);
        var releaseNear = new CountDownLatch(1);
        var releaseFar = new CountDownLatch(1);
        var stale = new AtomicInteger();
        var commits = new AtomicInteger();
        var notifications = new ConcurrentLinkedQueue<Outcome>();
        try (var clock = new IndependentRegions<String>(2, 1, 2, 1, Thread.currentThread().getThreadGroup())) {
            try {
                var near = clock.simulate(pos("world", -1), 0, n -> {
                    entered.countDown(); hold(releaseNear); return n + 1;
                }, 1).orElseThrow();
                var far = clock.simulate(pos("world", 8), 0, n -> {
                    if (n == 0) { entered.countDown(); hold(releaseFar); }
                    return n + 1;
                }, 2).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "clock workers did not saturate");
                var parked = clock.submit(job(stale::incrementAndGet, stale), 1);
                parked.result().thenAccept(notifications::add);
                clock.drain();
                check(clock.status().contains("clockParked=1 ") && parked.cancel(), "cancel parked admission");
                clock.drain();
                check(List.copyOf(notifications).equals(List.of(Outcome.CANCELLED)) && clock.stats().cells() == 2
                        && clock.stats().pending() == 0, "cancellation waited for a worker");
                releaseFar.countDown();
                until(() -> far.snapshot().ticks() == 2, "distant clock stalled after cancellation");
                check(near.snapshot().ticks() == 0, "neighbour released early");
                releaseNear.countDown();
                until(() -> clock.stats().cells() == 0, "cancelled waiter survived neighbour release");
                var fresh = clock.submit(job(() -> {}, commits), 1);
                clock.drain();
                until(() -> clock.stats().ready() == 1, "reused cell stranded behind stale reservation");
                clock.drain();
                until(() -> clock.stats().cells() == 0, "reused cell did not retire");
                var stats = clock.stats();
                check(fresh.result().toCompletableFuture().get(4, TimeUnit.SECONDS) == Outcome.COMMITTED
                        && commits.get() == 1 && stale.get() == 0 && notifications.size() == 1, "stale work or duplicate delivery");
                check(stats.pending() == 0 && stats.ready() == 0 && stats.running() == 0 && stats.steps() == 1
                        && stats.skipped() == 1 && stats.committed() == 1 && stats.conflicts() == 1
                        && clock.residents().attached() == 0 && clock.residents().ticks() == 3
                        && clock.status().contains("clockParked=0 clockTurns=0 clockHandoffs=0 "), "cancelled handoff leaked");
            } finally { releaseNear.countDown(); releaseFar.countDown(); }
        }
    }

    private void migrateIntoCancelledWaiter() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var cancelledWork = new AtomicInteger();
        var commits = new AtomicInteger();
        var outcomes = new ConcurrentLinkedQueue<Outcome>();
        try (var clock = new IndependentRegions<String>(2, 1, 2, 2, Thread.currentThread().getThreadGroup())) {
            try {
                var moving = clock.simulate(pos("world", -1), 10, n -> {
                    if (calls.getAndIncrement() == 0) { entered.countDown(); hold(release); return 999; }
                    return n + 1;
                }, 1).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "source step did not start");
                var waiter = clock.submit(job(cancelledWork::incrementAndGet, cancelledWork), 1);
                waiter.result().thenAccept(outcomes::add);
                clock.drain();
                until(() -> timing(clock, 0).parked(), "destination did not park");
                check(waiter.cancel(), "destination cancellation rejected");
                moving.pause();
                check(moving.move(pos("world", 0)), "paused resident did not migrate");
                clock.drain();
                check(List.copyOf(outcomes).equals(List.of(Outcome.CANCELLED)) && timing(clock, 0).parked(),
                        "cancelling the last queued job retired the migrated resident");
                var fresh = clock.submit(job(() -> {}, commits), 1);
                fresh.result().thenAccept(outcomes::add);
                clock.drain();
                var far = clock.simulate(pos("world", 8), 0, n -> n + 1, 2).orElseThrow();
                until(() -> far.snapshot().ticks() == 2, "distant clock stalled during migration");
                check(calls.get() == 1 && moving.snapshot().ticks() == 0 && clock.stats().steps() == 0,
                        "destination ran before source returned");
                release.countDown();
                until(() -> clock.stats().ready() == 1 && clock.stats().cells() == 0, "destination did not drain");
                clock.drain();
                var result = moving.snapshot();
                check(!result.attached() && result.key().x() == 0 && result.ticks() == 1 && result.value() == 11
                        && calls.get() == 2 && clock.residents().stale() == 1, "stale source step survived migration");
                var stats = clock.stats();
                check(List.copyOf(outcomes).equals(List.of(Outcome.CANCELLED, Outcome.COMMITTED))
                        && cancelledWork.get() == 0 && commits.get() == 1 && stats.steps() == 1
                        && stats.skipped() == 1 && stats.committed() == 1, "wrong destination delivery");
                check(stats.pending() == 0 && stats.ready() == 0 && stats.running() == 0 && clock.residents().attached() == 0
                        && clock.status().contains("clockParked=0 clockTurns=0 clockHandoffs=1 "), "migration leaked a turn");
            } finally { release.countDown(); }
        }
    }

    private void quickMigration(int workers, RegionMailbox.Promise promise) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var resumed = new AtomicLong();
        try (var clock = new IndependentRegions<String>(workers, 1, 1, 1, Thread.currentThread().getThreadGroup())) {
            try {
                var moving = clock.simulate(pos("world", 0), 10, n -> {
                    if (calls.getAndIncrement() == 0) { entered.countDown(); hold(release); return 999; }
                    resumed.set(System.nanoTime());
                    return n + 1;
                }, 1, promise).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "quick migration source did not start");
                long before = field(moving, "lastStart").getLong(moving);
                check(moving.move(pos("world", 8)), "quick migration rejected");
                release.countDown();
                until(() -> clock.stats().cells() == 0, "quick migration stalled");
                var result = moving.snapshot();
                check(resumed.get() - before >= TimeUnit.MILLISECONDS.toNanos(50), "transfer skipped its cooldown");
                check(!result.attached() && result.value() == 11 && result.ticks() == 1 && calls.get() == 2
                        && clock.residents().stale() == 1 && clock.stats().pulses() == 2
                        && timing(clock, 8).view().ticks() == 1,
                        "transfer cooldown consumed an empty turn " + clock.timings(2));
            } finally { release.countDown(); }
        }
    }

    private static java.lang.reflect.Field field(Object object, String name) throws ReflectiveOperationException {
        var field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    // Stretch only the migration deadlines. Force a callback to be inside pulse when cancelled.
    private void earlierMigration() throws Exception {
        try (var clock = new IndependentRegions<String>(1, 1, 4, 1, Thread.currentThread().getThreadGroup())) {
            var a = clock.attach(pos("world", 8), 0, n -> n + 1).orElseThrow();
            var b = clock.attach(pos("world", 16), 0, n -> n + 1).orElseThrow();
            var c = clock.attach(pos("world", 24), 0, n -> n + 1).orElseThrow();
            until(() -> a.snapshot().ticks() > 0 && b.snapshot().ticks() > 0 && c.snapshot().ticks() > 0,
                    "sources did not start");
            a.pause();
            b.pause();
            c.pause();
            until(() -> clock.stats().cells() == 0, "sources did not retire");
            long prior = clock.residents().ticks();
            var home = pos("world", 0);
            var lock = field(clock, "lock").get(clock);
            var start = field(a, "lastStart");
            Thread old;
            ScheduledFuture<?> early;
            synchronized (lock) {
                long now = System.nanoTime();
                start.setLong(a, now + TimeUnit.SECONDS.toNanos(90));
                start.setLong(b, now + TimeUnit.SECONDS.toNanos(30));
                start.setLong(c, now + TimeUnit.SECONDS.toNanos(60));
                a.move(home);
                var lane = field(a, "lane").get(a);
                var wakeup = field(lane, "wakeup");
                var late = (ScheduledFuture<?>) wakeup.get(lane);
                check(late.getDelay(TimeUnit.SECONDS) > 70, "missing transfer alarm");
                old = new Thread((Runnable) late, "test-old-transfer");
                old.setDaemon(true);
                old.start();
                until(() -> old.getState() == Thread.State.BLOCKED
                        && Arrays.stream(old.getStackTrace()).anyMatch(f -> f.getMethodName().equals("pulse")),
                        "transfer callback did not enter pulse");
                b.move(home);
                early = (ScheduledFuture<?>) wakeup.get(lane);
                check(late.isCancelled() && early.getDelay(TimeUnit.SECONDS) <= 30
                        && early.getDelay(TimeUnit.SECONDS) > 10, "earlier transfer ignored");
                c.move(home);
                check(wakeup.get(lane) == early, "later transfer displaced earlier one");
            }
            old.join(4000);
            synchronized (lock) {
                var lane = field(a, "lane").get(a);
                check(!old.isAlive() && field(lane, "wakeup").get(lane) == early,
                        "old callback consumed the new alarm");
                clock.simulate(home, 0, n -> n + 1, 1).orElseThrow();
                check(early.isCancelled(), "ready sibling did not preempt the transfer alarm");
            }
            until(() -> clock.residents().attached() == 3 && clock.stats().running() == 0, "ready sibling stalled");
            check(timing(clock, 0).view().ticks() == 1 && clock.residents().ticks() == prior + 1,
                    "a cooling migrant advanced alongside the ready sibling");
        }
    }

    private void dormantMigration(RegionMailbox.Promise promise) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var releaseSibling = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var clock = new IndependentRegions<String>(3, 1, 3, 3, Thread.currentThread().getThreadGroup())) {
            try {
                var moving = clock.simulate(pos("world", 0), 10, n -> {
                    if (calls.getAndIncrement() == 0) { entered.countDown(); hold(release); return 999; }
                    return n + 1;
                }, 1, promise).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "source step did not start");
                check(moving.move(pos("world", 8)), "first migration rejected");
                var near = clock.simulate(pos("world", 9), 0, n -> n + 1, 4).orElseThrow();
                var far = clock.simulate(pos("world", 16), 0, n -> n + 1, 5).orElseThrow();
                until(() -> near.snapshot().ticks() == 4 && far.snapshot().ticks() == 5 && clock.stats().running() == 1,
                        "destination neighbour or distant control stalled");
                var held = clock.stats();
                check(held.pulses() == 9 && held.conflicts() == 0 && calls.get() == 1 && moving.snapshot().ticks() == 0,
                        "in-flight migrant consumed a pulse or blocked its neighbour " + clock.timings(4));
                var waiting = timing(clock, 8);
                check(waiting.live() && !waiting.parked() && !waiting.view().running() && waiting.view().queued() == 1
                        && waiting.samples() == 0 && waiting.mspt() == -1 && waiting.inFlightNanos() == 0,
                        "dormant binding counted as active work");
                var once = clock.simulate(pos("world", 8), 0, n -> n + 1, 1).orElseThrow();
                until(() -> once.snapshot().ticks() == 1 && clock.stats().running() == 1, "shared destination stalled");
                var control = clock.simulate(pos("world", 16), 0, n -> n + 1, 5).orElseThrow();
                until(() -> control.snapshot().ticks() == 5 && clock.stats().running() == 1, "control stalled");
                check(clock.stats().pulses() == 15 && calls.get() == 1 && moving.snapshot().ticks() == 0,
                        "destination kept pulsing after its ready member retired " + clock.timings(4));
                // An overdue sibling gives the neighbour its turn. The migrant still cannot run.
                clock.simulate(pos("world", 8), 0, n -> { hold(releaseSibling); return n + 1; }, 1).orElseThrow();
                until(() -> timing(clock, 8).inFlightNanos() >= TimeUnit.MILLISECONDS.toNanos(60), "sibling not overdue");
                var next = clock.simulate(pos("world", 9), 0, n -> n + 1, 1).orElseThrow();
                until(() -> timing(clock, 9).parked(), "neighbour did not wait");
                releaseSibling.countDown();
                until(() -> next.snapshot().ticks() == 1 && clock.stats().running() == 1, "neighbour stranded");
                check(clock.stats().conflicts() == 1 && clock.stats().pulses() == 17,
                        "overdue destination requested an empty turn " + clock.timings(4));
                check(moving.move(pos("world", 24)), "second migration rejected");
                release.countDown();
                until(() -> !moving.snapshot().attached() && clock.stats().cells() == 0, "latest destination did not drain");
                var result = moving.snapshot();
                check(result.key().x() == 24 && result.ticks() == 1 && result.value() == 11 && calls.get() == 2
                        && clock.residents().equals(new IndependentRegions.Residents(0, 18, 2, 1, 0, 0))
                        && clock.timings(5).stream().anyMatch(t -> t.view().key().x() == 24 && t.view().ticks() == 1),
                        "stale source result or wrong destination after migration");
            } finally { release.countDown(); releaseSibling.countDown(); }
        }
    }

    private void dormantReservation() throws Exception {
        var entered = new CountDownLatch(2);
        var releaseA = new CountDownLatch(1);
        var releaseC = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var clock = new IndependentRegions<String>(2, 1, 3, 3, Thread.currentThread().getThreadGroup())) {
            try {
                var moving = clock.simulate(pos("world", 8), 10, n -> {
                    if (calls.getAndIncrement() == 0) { entered.countDown(); hold(releaseA); return 999; }
                    return n + 1;
                }, 1).orElseThrow();
                clock.simulate(pos("world", 1), 0, n -> {
                    entered.countDown(); hold(releaseC); return n + 1;
                }, 1).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "A and C did not occupy both workers");
                long heldSince = System.nanoTime();
                var waiter = clock.submit(job(() -> { throw new AssertionError("cancelled B computed"); }, new AtomicInteger()), 1);
                clock.drain();
                check(timing(clock, 0).parked() && moving.move(pos("world", 0)) && waiter.cancel(),
                        "B did not accept the migrant behind C");
                clock.drain();
                check(waiter.result().toCompletableFuture().get(4, TimeUnit.SECONDS) == Outcome.CANCELLED
                        && timing(clock, 0).parked(), "cancellation lost B's waiting turn");
                until(() -> System.nanoTime() - heldSince >= TimeUnit.MILLISECONDS.toNanos(50), "A still within its period");
                // D queues before C grants B. The sole free worker must park D behind B's reservation.
                var follower = clock.simulate(pos("world", -1), 0, n -> n + 1, 1).orElseThrow();
                releaseC.countDown();
                until(() -> follower.snapshot().ticks() == 1 && clock.stats().running() == 1,
                        "dormant B stranded its follower");
                var held = clock.stats();
                check(held.pulses() == 2 && held.conflicts() == 2 && held.steps() == 0 && calls.get() == 1
                        && timing(clock, 0).samples() == 0 && timing(clock, 0).view().ticks() == 0
                        && clock.status().contains("clockParked=0 clockTurns=0 clockHandoffs=2 "),
                        "B consumed a dormant reservation or leaked a turn " + clock.timings(4));
                releaseA.countDown();
                until(() -> clock.stats().cells() == 0, "B did not resume after A returned");
                var result = moving.snapshot();
                check(result.key().x() == 0 && result.ticks() == 1 && result.value() == 11 && calls.get() == 2
                        && clock.residents().stale() == 1 && clock.stats().pulses() == 4,
                        "B did not publish exactly one fresh step");
            } finally { releaseA.countDown(); releaseC.countDown(); }
        }
    }

    private static IndependentRegions.Timing<String> timing(IndependentRegions<String> clock, int x) {
        return clock.timings(3).stream().filter(t -> t.view().key().x() == x).findFirst().orElseThrow();
    }

    private void cellTimings() throws Exception {
        // Synthetic nanoseconds keep the open left edge and a full second of inactivity deterministic.
        var ring = new CellTiming(0);
        var view = new IndependentRegions.View<>(new IndependentRegions.Key<>("world", 0, 0), 2, 4_000_000, 4_000_000, 0, false);
        ring.complete(100_000_000, 2_000_000);
        var idle = ring.snapshot(view, false, 2_000_000_000, 0, 0, false);
        check(idle.samples() == 1 && idle.tps() == -1 && idle.mspt() == 2 && idle.windowNanos() == 100_000_000,
                "delayed cleanup aged out the last pulse");
        ring.complete(200_000_000, 4_000_000);
        check(ring.snapshot(view, true, 999_999_999, 0, 0, false).tps() == -1, "fabricated warm-up rate");
        var full = ring.snapshot(view, true, 1_000_000_000, 0, 0, false);
        var edge = ring.snapshot(view, true, 1_100_000_000, 0, 0, false);
        var stalled = ring.snapshot(view, true, 1_200_000_000, 0, 0, false);
        check(full.tps() == 2 && full.mspt() == 3 && edge.tps() == 1 && edge.mspt() == 4
                && stalled.tps() == 0 && stalled.mspt() == -1, "incorrect one-second clock window");
        for (int i = 1; i <= 48; i++) ring.complete(1_200_000_000L + i * 50_000_000L, 1_000_000);
        var wrapped = ring.snapshot(view, true, 3_600_000_000L, 0, 0, false);
        check(wrapped.tps() == 20 && wrapped.samples() == 20 && wrapped.mspt() == 1, "clock history wrapped incorrectly");
        var rollover = new CellTiming(Long.MAX_VALUE - 500_000_000L);
        rollover.complete(Long.MAX_VALUE - 250_000_000L, 3_000_000);
        rollover.complete(Long.MIN_VALUE + 249_999_999L, 5_000_000);
        var across = rollover.snapshot(view, true, Long.MIN_VALUE + 499_999_999L, 0, 0, false);
        check(across.tps() == 2 && across.mspt() == 4, "nanoTime rollover changed the sampling window");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var restarted = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var home = pos("world", 0);
        try (var clock = new IndependentRegions<String>(2, 1, 3, 3, Thread.currentThread().getThreadGroup())) {
            try {
                var old = clock.simulate(home, 0, n -> {
                    entered.countDown(); hold(release); return n + 1;
                }, 1).orElseThrow();
                check(entered.await(4, TimeUnit.SECONDS), "timed pulse did not start");
                var near = clock.attach(pos("world", 1), 0, n -> n + 1).orElseThrow();
                until(() -> timing(clock, 1).parked(), "timed neighbour did not park");
                var far = clock.attach(pos("world", 8), 0, n -> n + 1).orElseThrow();
                until(() -> {
                    var active = timing(clock, 8);
                    return active.live() && active.samples() > 0 && active.mspt() >= 0 && Double.isFinite(active.mspt())
                            && active.view().ticks() >= 2;
                }, "no completed samples from the distant cell");
                var busy = timing(clock, 0);
                check(busy.live() && busy.view().running() && busy.inFlightNanos() > 0 && busy.samples() == 0
                        && busy.mspt() == -1 && !busy.parked(), "unfinished pulse counted as a sample");
                var waiting = timing(clock, 1);
                check(waiting.live() && waiting.parked() && waiting.waitingNanos() > 0 && !waiting.view().running()
                        && waiting.inFlightNanos() == 0 && waiting.samples() == 0, "parked time counted as work");
                near.close();
                var retired = timing(clock, 1);
                check(!retired.live() && !retired.parked() && retired.waitingNanos() == 0 && retired.tps() == -1
                        && retired.samples() == 0, "retired neighbour still waiting");
                far.close();
                until(() -> clock.stats().cells() == 1, "distant cell did not retire");

                // Rebind while the old worker still owns the cell. Inspect the first new pulse before it returns.
                clock.setEnabled(false);
                check(clock.timings(3).isEmpty() && clock.status().contains("clockDraining=1 "),
                        "stopped generation was counted as a current cell or lost its worker");
                clock.setEnabled(true);
                var fresh = clock.simulate(home, 0, n -> {
                    restarted.countDown(); hold(finish); return n + 1;
                }, 1).orElseThrow();
                var rebound = timing(clock, 0);
                check(rebound.live() && rebound.view().draining() && !rebound.view().running()
                        && !rebound.parked() && rebound.inFlightNanos() == 0 && rebound.samples() == 0
                        && clock.status().contains("clockDraining=1 "), "rebind hid the old worker");
                release.countDown();
                check(restarted.await(4, TimeUnit.SECONDS), "rebound pulse did not start");
                var current = timing(clock, 0);
                check(current.live() && current.view().running() && !current.view().draining()
                        && clock.status().contains("clockDraining=0 ") && current.view().ticks() == 0 && current.samples() == 0
                        && current.mspt() == -1, "old pulse polluted the new generation");
                finish.countDown();
                until(() -> clock.stats().cells() == 0, "rebound cell did not retire");
                var last = timing(clock, 0);
                check(!last.live() && last.inFlightNanos() == 0 && last.samples() == 1 && last.mspt() >= 0
                        && old.snapshot().ticks() == 0 && fresh.snapshot().ticks() == 1, "wrong generation in timing history");
            } finally { release.countDown(); finish.countDown(); }
        }
    }

    private void parkedMigration() throws Exception {
        var gate=new CountDownLatch(1);
        var entered=new CountDownLatch(1);
        try(var pool=new IndependentRegions<String>(4,1,64,32,Thread.currentThread().getThreadGroup())) {
            try {
                pool.simulate(pos("w",0),0,n->{entered.countDown();hold(gate);return n+1;},1).orElseThrow();
                check(entered.await(2,TimeUnit.SECONDS),"moving test gate not entered");
                var moving=pool.simulate(pos("w",-1),0,n->n+1,1).orElseThrow();
                until(()->pool.stats().conflicts()>0,"neighbour not blocked");
                check(moving.move(pos("w",12)),"blocked migration rejected");
                until(()->!moving.snapshot().attached(),"stale waiter blocked migration");
                check(moving.snapshot().ticks()==1 && moving.snapshot().value()==1,"duplicate migrated tick");
                var gone=pool.attach(pos("w",-1),0,n->n+1).orElseThrow();
                until(()->pool.stats().conflicts()>=2,"second neighbour not parked");
                gone.close();
                var stopped=pool.attach(pos("w",1),0,n->n+1).orElseThrow();
                until(()->pool.stats().conflicts()>=3,"unregistered neighbour");
                pool.setEnabled(false);
                check(!stopped.snapshot().attached() && stopped.snapshot().ticks()==0,"stop leaked parked binding");
                pool.setEnabled(true);
                var fresh=pool.simulate(pos("w",1),0,n->n+1,1).orElseThrow();
                until(()->pool.stats().conflicts()>=4,"new wave overlapped old pulse");
                gate.countDown();
                until(()->!fresh.snapshot().attached() && pool.stats().cells()==0,"fresh reservation leaked");
                check(fresh.snapshot().ticks()==1 && gone.snapshot().ticks()==0,"wrong owner after reactivation");
            } finally { gate.countDown(); }
        }
    }

    private void shortHalo() throws Exception {
        var gate = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        try(var pool=new IndependentRegions<String>(4,1,64,32,Thread.currentThread().getThreadGroup())) {
            try {
                pool.simulate(pos("w",0),0,n->{entered.countDown();hold(gate);return n+1;},1).orElseThrow();
                check(entered.await(2,TimeUnit.SECONDS),"direct blocker not running");
                var near=pool.simulate(pos("w",1),0,n->n+1,1).orElseThrow();
                until(()->pool.stats().conflicts()>0,"adjacent not parked");
                var second=pool.simulate(pos("w",2),0,n->n+1,4).orElseThrow();
                var other=pool.simulate(pos("w",8),0,n->n+1,6).orElseThrow();
                until(()->!other.snapshot().attached(),"distant control stalled");
                check(second.snapshot().ticks()>0,"a parked neighbour extended the exclusion radius");
                check(near.snapshot().ticks()==0,"busy neighbour overlap");
                gate.countDown();
                until(()->!near.snapshot().attached()&&!second.snapshot().attached(),"blocked cells did not drain");
                check(near.snapshot().ticks()==1 && second.snapshot().ticks()==4,"neighbour progress lost");
            } finally { gate.countDown(); }
        }
    }

    // A and C are two cells apart. Each keeps running while the other
    // finishes. B must get a turn between them without locking C behind
    // an indefinitely blocked A. All timing is driven by actual pulses.
    private enum Turn { RELEASE, EXPIRE, RETRY, MIGRATE, REMOVE, STOP }

    private void alternatingBlockers(Turn action) throws Exception {
        var left1=new CountDownLatch(1);
        var left2=new CountDownLatch(1);
        var right1=new CountDownLatch(1);
        var right2=new CountDownLatch(1);
        var started=new AtomicInteger();
        var running=new AtomicInteger();
        var order=new ConcurrentLinkedQueue<String>();
        try(var q=new IndependentRegions<String>(4,1,32,16,Thread.currentThread().getThreadGroup())) {
            try {
                var a=q.simulate(pos("w",0),0,n->{
                    running.incrementAndGet();
                    started.getAndUpdate(v->v|(n==0?1:4));
                    hold(n==0?left1:left2);
                    running.decrementAndGet();
                    return n+1;
                },action==Turn.RETRY?3:2).orElseThrow();
                until(()->started.get()==1,"left did not start");
                var b=q.simulate(pos("w",1),0,n->{
                    order.add(action==Turn.MIGRATE?"migrated":running.get()==0?"middle":"overlap");
                    return n+1;
                },1).orElseThrow();
                until(()->q.stats().conflicts()==1,"middle not waiting on left");
                var c=q.simulate(pos("w",2),0,n->{
                    running.incrementAndGet();
                    if(n==0)started.getAndUpdate(v->v|2);
                    else order.add("right");
                    hold(n==0?right1:right2);
                    running.decrementAndGet();
                    return n+1;
                },2).orElseThrow();
                until(()->started.get()==3,"parked middle blocked right");
                var far=q.simulate(pos("w",12),0,n->n+1,3).orElseThrow();
                until(()->!far.snapshot().attached(),"distant steps stalled");
                left1.countDown();
                until(()->started.get()==7,"first handoff stopped unrelated work");
                right1.countDown();
                until(()->q.stats().conflicts()>=2 || !order.isEmpty(),"no repeat attempt");
                if(action==Turn.MIGRATE || action==Turn.REMOVE || action==Turn.STOP) {
                    check(q.status().contains("clockYielding=1 clockYieldWindows=1 "),"no live turn to retire");
                    if(action==Turn.STOP) {
                        q.setEnabled(false);
                        q.setEnabled(true);
                    } else if(action==Turn.REMOVE) b.close();
                    else check(b.move(pos("other",1)),"turn did not migrate");
                    check(q.status().contains("clockParked=0 ") && q.status().contains("clockYielding=0 "),
                            "handoff or timer survived retirement");
                    // Reusing the same key must not let the old timer wake a
                    // new resident behind the still-running left neighbour.
                    var fresh=q.simulate(pos("w",1),0,n->n+1,1).orElseThrow();
                    var control=q.simulate(pos("w",14),0,n->n+1,4).orElseThrow();
                    until(()->!control.snapshot().attached(),"turn cleanup blocked remote steps");
                    check(q.status().contains("clockYieldExpired=0") && fresh.snapshot().ticks()==0,
                            "stale expiry touched a reused key");
                    if(action!=Turn.STOP)check(order.contains("right"),"releasing a turn stranded its follower");
                    else check(order.isEmpty(),"old follower started after stop");
                    left2.countDown();right2.countDown();
                    until(()->q.stats().cells()==0 && !fresh.snapshot().attached(),"reused turn failed to finish");
                    check(order.contains("migrated")==(action==Turn.MIGRATE),"migration outcome");
                    check(fresh.snapshot().ticks()==1 && b.snapshot().ticks()==(action==Turn.MIGRATE?1:0),
                            "wrong generation after turn retirement");
                    check(q.status().contains("clockParked=0 clockTurns=0 "),"retirement leaked reservations");
                    return;
                }
                boolean retry=action==Turn.RETRY;
                boolean holdLeft=action==Turn.EXPIRE || retry;
                if(holdLeft) {
                    until(()->!order.isEmpty(),"bounded turn blocked unrelated work indefinitely");
                    check("right".equals(order.peek()),"middle overlapped stalled outer step");
                    check(q.status().contains("clockYieldExpired=1"),"missing expiry");
                    if(retry) {
                        // A real handoff after expiry must give the same waiter a second chance.
                        var control=q.simulate(pos("w",14),0,n->n+1,3).orElseThrow();
                        until(()->!control.snapshot().attached(),"expiry stalled an unrelated cell");
                        check(q.status().contains("clockYieldWindows=1 "),"expiry renewed itself");
                        left2.countDown();
                        until(()->q.status().contains("clockYieldWindows=2 ") || !a.snapshot().attached(),
                                "left retry did not settle");
                        check(q.status().contains("clockYieldWindows=2 "),"handoff lost the expired turn");
                    }
                    right2.countDown();
                    until(()->!c.snapshot().attached(),"right failed to finish independently");
                }
                left2.countDown();
                until(()->!b.snapshot().attached() || !order.isEmpty(),"middle never received a turn");
                if(!holdLeft)check("middle".equals(order.peek()),"alternating blockers starved the middle cell");
                right2.countDown();
                until(()->!a.snapshot().attached() && !b.snapshot().attached() && !c.snapshot().attached()
                        && q.stats().cells()==0,"turn cleanup");
                check(List.copyOf(order).equals(holdLeft?List.of("right","middle"):List.of("middle","right")),
                        "wrong order or simultaneous neighbours");
                check(a.snapshot().ticks()==(retry?3:2) && b.snapshot().ticks()==1 && c.snapshot().ticks()==2 && far.snapshot().ticks()==3,
                        "lost or repeated steps");
                check(q.status().contains("clockParked=0 clockTurns=0 ") &&
                        q.status().contains("clockYielding=0 clockYieldWindows="+(retry?2:1)+" "),"stale priority");
            } finally {
                left1.countDown();left2.countDown();right1.countDown();right2.countDown();
            }
        }
    }

    private void alternate() throws Exception {
        var gate = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var seen = new ConcurrentLinkedQueue<Integer>();
        var overlap = new AtomicBoolean();
        var tasks = new ArrayList<IndependentRegions<String>.Resident<Integer>>();
        var inside = new AtomicInteger();
        try(var pool=new IndependentRegions<String>(4,1,64,32,Thread.currentThread().getThreadGroup())) {
            try {
                for(int id=0;id<4;id++){
                    int here=id;
                    tasks.add(pool.simulate(new RegionMailbox.Location<>("w",id/2,id%2),0,n->{
                        if(inside.incrementAndGet()!=1)overlap.set(true);
                        if(here==0 && n==0){entered.countDown();hold(gate);}
                        seen.add(here);
                        inside.decrementAndGet();
                        return n+1;
                    },6).orElseThrow());
                    if(id==0)check(entered.await(2,TimeUnit.SECONDS),"first writer missed");
                    else until(()->pool.stats().conflicts()>=here,"neighbour did not park in order");
                }
                gate.countDown();
                until(()->pool.stats().cells()==0,"cluster failed to retire");
                check(!overlap.get()&&seen.size()==24,"overlap in four-way conflict");
                check(new ArrayList<>(seen).subList(0,4).equals(List.of(0,1,2,3)),"initial FIFO order lost "+seen);
                for(var job:tasks)check(job.snapshot().ticks()==6 && job.snapshot().value()==6,"lost conflict step");
            } finally { gate.countDown(); }
        }
    }

    // Many contending rings, including diagonal conflicts, wrap through
    // several generations of links. Validate actual concurrent entry, not
    // just counters reported by the scheduler.
    private void contestedGrid() throws Exception {
        final int side=11,steps=5;
        var active=new HashSet<Integer>();
        var failures=new AtomicInteger();
        var jobs=new ArrayList<IndependentRegions<String>.Resident<Integer>>();
        try(var pool=new IndependentRegions<String>(8,1,512,64,Thread.currentThread().getThreadGroup())){
            for(int i=0;i<side*side;i++){
                int index=(i*53)%(side*side),x=index%side,z=index/side;
                var pos=new RegionMailbox.Location<>("w",x-5,z-5);
                jobs.add(pool.simulate(pos,0,n->{
                    synchronized(active) {
                        for(int k:active)if(Math.abs(k%side-x)<=1&&Math.abs(k/side-z)<=1)failures.incrementAndGet();
                        if(!active.add(index))failures.incrementAndGet();
                    }
                    java.util.concurrent.locks.LockSupport.parkNanos(300_000L);
                    synchronized(active){if(!active.remove(index))failures.incrementAndGet();}
                    return n+1;
                },steps).orElseThrow());
            }
            until(()->pool.stats().cells()==0,"parked grid did not drain");
            check(failures.get()==0&&active.isEmpty(),"contested halo overlap");
            check(pool.residents().ticks()==(long)side*side*steps,"incorrect accepted step count");
            for(var job:jobs)check(!job.snapshot().attached()&&job.snapshot().value()==steps,"lost queued pulse");
            check(pool.status().contains("clockParked=0 clockTurns=0 "),"leaked waiter after last release");
        }
    }

    private void isolated() throws Exception {
        var gate = new CountDownLatch(1);
        try (var scheduler = new IndependentRegions<String>(4,4,32,4,Thread.currentThread().getThreadGroup())) {
            var started = new CountDownLatch(1);
            var blocked = scheduler.attach(pos("world",-1), 0, n -> {
                started.countDown();
                hold(gate);
                return n+1;
            }).orElseThrow();
            try {
                check(started.await(2,TimeUnit.SECONDS), "slow cell never started");
                var near = scheduler.attach(pos("world",0), 0, n -> n+1).orElseThrow();
                var far = scheduler.attach(pos("world",128), 0, n -> n+1).orElseThrow();
                var nether = scheduler.attach(pos("nether",-1), 0, n -> n+1).orElseThrow();
                until(() -> far.snapshot().ticks() >= 9 && nether.snapshot().ticks() >= 9, "far or separate world stalled");
                check(near.snapshot().ticks()==0, "adjacent worker ran in halo");
                check(blocked.snapshot().ticks()==0, "publication before completion");
                check(blocked.snapshot().key().x()==-1 && blocked.snapshot().key().z()==-1, "negative cells");
                check(far.snapshot().ticks() < 45, "burst while owner idle");
                check(scheduler.stats().conflicts()>0 && scheduler.stats().peak()>=2,"no parallelism");
                gate.countDown();
                until(() -> near.snapshot().ticks()>=2 && blocked.snapshot().ticks()>=2,"failed to resume");
                check(!blocked.move(pos("world",-3)), "same cell transfer");
                check(blocked.snapshot().generation()==1, "spurious fence");
            } finally { gate.countDown(); }
        }
    }

    private void migrate() throws Exception {
        var gate=new CountDownLatch(1);
        try (var scheduler=new IndependentRegions<String>(4,4,8,2,Thread.currentThread().getThreadGroup())) {
            var entered=new CountDownLatch(1);
            var calls=new AtomicInteger();
            var active=new AtomicInteger();
            var peak=new AtomicInteger();
            var actor=scheduler.attach(pos("world",-8), 10, n -> {
                peak.accumulateAndGet(active.incrementAndGet(),Math::max);
                try {
                    if (calls.getAndIncrement()==0) {
                        entered.countDown();
                        hold(gate);
                        return 99999;
                    }
                    return n+1;
                } finally { active.decrementAndGet(); }
            }).orElseThrow();
            try {
                check(entered.await(2,TimeUnit.SECONDS), "generation 1 blocked");
                check(actor.move(pos("world",96)), "far move");
                Thread.sleep(95);
                check(calls.get()==1, "two writers for one actor");
                check(actor.move(pos("the_end",96)), "dimension change");
                check(actor.move(pos("world",-8)), "ABA");
                check(actor.snapshot().generation()==4 && actor.snapshot().value()==10, "handoff lost state");
                gate.countDown();
                until(() -> actor.snapshot().ticks()>=3, "actor did not resume");
                var s=actor.snapshot();
                check(s.value()==10+s.ticks() && s.value()<100, "late publication escaped fence");
                check(peak.get()==1 && scheduler.residents().stale()==1, "missed stale writer");
                check(scheduler.residents().migrations()==3, "transfer count");
                actor.close();actor.close();
                check(!actor.snapshot().attached() && !actor.move(pos("the_end",0)), "revived closed actor");
                var saved=actor.snapshot();
                Thread.sleep(75);
                check(actor.snapshot()==saved,"post-close write");
            } finally { gate.countDown(); }
        }
    }

    private void lifecycle() throws Exception {
        var gate=new CountDownLatch(1);
        try (var scheduler=new IndependentRegions<String>(3,4,2,2,Thread.currentThread().getThreadGroup())) {
            var slow=new CountDownLatch(1);
            var a=scheduler.attach(pos("world",0),0,n->{slow.countDown();hold(gate);return n+1;}).orElseThrow();
            try {
                check(slow.await(2,TimeUnit.SECONDS),"never entered slow worker");
                var b=scheduler.attach(pos("world",10),4,n->n+1).orElseThrow();
                check(scheduler.attach(pos("nether",9),0,n->n).isEmpty(),"quota bypassed");
                var badThread = CompletableFuture.runAsync(()->b.move(pos("world",20)));
                try { badThread.join(); throw new AssertionError("foreign writer"); }
                catch (CompletionException ex) { check(ex.getCause() instanceof IllegalStateException, "wrong guard"); }
                b.close();
                var crash=scheduler.attach(pos("nether",8),1,n->{throw new IllegalArgumentException("probe");}).orElseThrow();
                until(()->!crash.snapshot().attached(),"failure not retired");
                check(crash.snapshot().failure() instanceof IllegalArgumentException, "lost failure");
                check(scheduler.residents().failed()==1 && scheduler.residents().attached()==1, "quota after failure");
                scheduler.setEnabled(false);
                check(!a.snapshot().attached() && a.snapshot().value()==0,"disable did not fence");
                check(scheduler.attach(pos("world",10),4,n->n+1).isEmpty(), "disabled admission");
                scheduler.setEnabled(true);
                var again=scheduler.attach(pos("world",0),0,n->n+1).orElseThrow();
                gate.countDown();
                until(()->again.snapshot().ticks()>1, "same lane re-enabled");
                check(a.snapshot().value()==0 && scheduler.residents().stale()==1, "late result after disable");
            } finally { gate.countDown(); }
        }
    }

    private void migrationStorm() throws Exception {
        var random=new Random(0x5246);
        try (var scheduler=new IndependentRegions<String>(4,4,8,2,Thread.currentThread().getThreadGroup())) {
            var record=scheduler.attach(pos("world",0),0L,n->n+1).orElseThrow();
            long changes=0;
            for(int i=0;i<12_000;i++) {
                String dim=i%7==0?"nether":"world";
                int x=random.nextInt();
                if(record.move(pos(dim,x)))changes++;
                var s=record.snapshot();
                check(s.key().x()==Math.floorDiv(x,4) && s.key().dimension().equals(dim),"wrong target");
                check(s.generation()==changes+1 && s.ticks()==s.value(),"mismatched publication");
                check(scheduler.stats().cells()<=5, "unbounded abandoned lanes");
            }
            until(()->record.snapshot().ticks()>0,"actor stalled after transfers");
            record.close();
            until(()->scheduler.stats().cells()==0,"lane not retired");
        }
    }
}

package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.Function;

/** Bad mod callbacks must finish their own handle without stranding the batch. */
final class CallbackIsolationTest {
    private final Thread owner = Thread.currentThread();
    private int assertions;

    private void check(boolean success) {
        if (!success || Thread.currentThread() != owner) throw new AssertionError("Callback isolation");
        assertions++;
    }

    private void failed(RegionTask task, Throwable error) {
        var result = task.result().toCompletableFuture();
        check(result.isCompletedExceptionally());
        try {
            result.join();
            throw new AssertionError("Missing callback failure");
        } catch (CompletionException ex) {
            check(ex.getCause() == error);
        }
        check(!task.cancel());
    }

    // Other JVM languages can throw checked exceptions or Throwable itself.
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void raise(Throwable failure) throws T {
        throw (T) failure;
    }

    private void promise(Throwable failure) {
        var promise = new RegionMailbox.Promise();
        promise.deliver(() -> raise(failure));
        failed(promise.task(), failure);
        var cancelled = new RegionMailbox.Promise();
        check(cancelled.task().cancel());
        var calls = new AtomicInteger();
        cancelled.deliver(calls::incrementAndGet);
        check(calls.get() == 0);
        check(cancelled.task().result().toCompletableFuture().join() == Outcome.CANCELLED);
    }

    private final class Wave {
        final List<RegionTask> tasks = new ArrayList<>();
        final AtomicInteger delivered = new AtomicInteger();
        final AtomicInteger committed = new AtomicInteger();
        final AtomicInteger computed = new AtomicInteger();
        final Throwable failure;

        Wave(Throwable failure, boolean parallel, Function<RegionMailbox.Work<String>, RegionTask> submit) {
            this.failure = failure;
            for (int i=0; i<4; i++) {
                int phase = i;
                var task = submit.apply(new RegionMailbox.Work<>() {
                    public RegionMailbox.Location<String> capture() {
                        if (phase == 0) raise(failure);
                        return new RegionMailbox.Location<>("level", phase*64, 0);
                    }
                    public void compute() {
                        if (phase == 1) raise(failure);
                        if ((Thread.currentThread() != owner) == parallel) computed.incrementAndGet();
                    }
                    public boolean commit() {
                        if (phase == 2) raise(failure);
                        if (Thread.currentThread() == owner) committed.incrementAndGet();
                        return true;
                    }
                });
                task.result().whenComplete((value, error) -> {
                    if (Thread.currentThread() == owner) delivered.incrementAndGet();
                });
                tasks.add(task);
            }
        }

        void verify() {
            for (int i=0; i<3; i++) failed(tasks.get(i), failure);
            var good = tasks.get(3).result().toCompletableFuture();
            check(good.isDone() && good.join() == Outcome.COMMITTED);
            check(computed.get() == 2 && committed.get() == 1);
            check(delivered.get() == 4);
        }
    }

    private void mailbox(Throwable failure, boolean parallel) {
        try (var pool = new BarrierPool("RF-Isolation", 2, owner.getThreadGroup());
             var box = new RegionMailbox<String>(pool, 4, 8, 8)) {
            var wave = new Wave(failure, parallel, box::submit);
            box.drain(parallel);
            wave.verify();
            check(box.pending() == 0 && box.status().contains("modErrors=3"));
        }
    }

    private void capturePolicy() {
        try (var pool = new BarrierPool("RF-Policy", 2, owner.getThreadGroup());
             var box = new RegionMailbox<String>(pool, 4, 4, 4)) {
            for (int failAt : List.of(1, 2)) {
                var failure = failAt == 1 ? new IOException("initial policy") : new Throwable("final policy");
                var wave = new Wave(failure, true, box::submit);
                var calls = new AtomicInteger();
                try {
                    box.drain(() -> {
                        if (calls.incrementAndGet() == failAt) raise(failure);
                        return true;
                    });
                    throw new AssertionError("Ignored policy failure");
                } catch (Throwable ex) {
                    check(ex == failure);
                }
                for (var task : wave.tasks) failed(task, failure);
                check(wave.delivered.get() == 4 && wave.computed.get() == 0 && box.pending() == 0);
            }
            for (boolean start : List.of(false, true)) for (boolean end : List.of(false, true)) {
                var allowed = new AtomicBoolean(start);
                var tasks = new ArrayList<RegionTask>();
                for (int x : List.of(-24, 24)) tasks.add(box.submit(new RegionMailbox.Work<>() {
                    private Thread ran;
                    public RegionMailbox.Location<String> capture() {
                        if (x == 24) allowed.set(end);
                        return new RegionMailbox.Location<>("level", x, 0);
                    }
                    public void compute() { ran = Thread.currentThread(); }
                    public boolean commit() {
                        check(ran != null && (ran == owner) == !(start && end));
                        return true;
                    }
                }));
                box.drain(allowed::get);
                for (var task : tasks) check(task.result().toCompletableFuture().getNow(null) == Outcome.COMMITTED);
                check(box.pending() == 0);
            }
            check(box.status().contains("modGroups=2 "));

            // Cancel the captured bridge and an uncaptured tail while switching off.
            // Reopening before dispatch restores permission for the two remaining cells.
            for (boolean reopen : List.of(false, true)) {
                var allowed = new AtomicBoolean(true);
                var policy = new ArrayList<Boolean>();
                var tasks = new ArrayList<RegionTask>();
                var events = new ArrayList<String>();
                var runs = new AtomicIntegerArray(5);
                var workers = new AtomicInteger();
                class Job implements RegionMailbox.Work<String> {
                    final int x;
                    Job(int x) { this.x = x; }
                    void submit() {
                        var task = box.submit(this);
                        tasks.add(task);
                        task.result().thenAccept(outcome -> ownerEvent(x + "=" + outcome));
                    }
                    void ownerEvent(String event) {
                        if (Thread.currentThread() == owner) events.add(event);
                    }
                    public RegionMailbox.Location<String> capture() {
                        ownerEvent("capture" + x);
                        if (x == 0) {
                            allowed.set(false);
                            check(tasks.get(0).cancel() && !tasks.get(0).cancel() && tasks.get(3).cancel());
                            new Job(16).submit();
                            box.drain(allowed::get);
                            check(box.pending() == 1 && tasks.stream()
                                    .noneMatch(t -> t.result().toCompletableFuture().isDone()));
                        } else if (x == 8) allowed.set(reopen);
                        return new RegionMailbox.Location<>("level", x, 0);
                    }
                    public void compute() {
                        runs.incrementAndGet(x / 4);
                        if (Thread.currentThread() != owner) workers.incrementAndGet();
                    }
                    public boolean commit() { ownerEvent("commit" + x); return true; }
                }
                for (int x : List.of(4, 0, 8, 12)) new Job(x).submit();
                box.drain(() -> {
                    boolean current = allowed.get();
                    policy.add(current);
                    return current;
                });
                check(policy.equals(List.of(true, reopen)) && workers.get() == (reopen ? 2 : 0));
                check(runs.get(0) == 1 && runs.get(1) == 0 && runs.get(2) == 1 && runs.get(3) == 0 && runs.get(4) == 0);
                check(events.equals(List.of("capture4", "capture0", "capture8", "4=CANCELLED", "commit0",
                        "0=COMMITTED", "commit8", "8=COMMITTED", "12=CANCELLED")));
                check(box.pending() == 1 && !tasks.get(4).result().toCompletableFuture().isDone());
                events.clear();
                box.drain(allowed::get);
                check(box.pending() == 0 && tasks.get(4).result().toCompletableFuture().getNow(null) == Outcome.COMMITTED);
                box.drain(allowed::get);
                check(events.equals(List.of("capture16", "commit16", "16=COMMITTED"))
                        && runs.get(4) == 1 && workers.get() == (reopen ? 2 : 0));
            }
            check(box.status().contains("modGroups=4 "));
        }
    }

    private void independent(Throwable failure) throws InterruptedException {
        try (var clocks = new IndependentRegions<String>(2, 4, 4, 4, owner.getThreadGroup())) {
            // The second wave needs every slot released by the first.
            for (int round = 1; round <= 2; round++) {
                var wave = new Wave(failure, true, work -> clocks.submit(work, 1));
                check(clocks.stats().pending() == 4);
                clocks.drain();
                long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while (clocks.stats().ready() < 3 && System.nanoTime()-deadline < 0) Thread.sleep(1);
                check(clocks.stats().ready() == 3);
                clocks.drain();
                wave.verify();
                var stats = clocks.stats();
                check(stats.pending()==0 && stats.failed()==3*round && stats.committed()==round);
            }
        }
    }

    private void fatal() {
        var problem = new InternalError("test marker");
        var promise = new RegionMailbox.Promise();
        try {
            promise.deliver(() -> { throw problem; });
            throw new AssertionError("Swallowed VM error");
        } catch (InternalError ex) {
            check(ex == problem);
        }
        try (var pool = new BarrierPool("RF-Propagation", 2, owner.getThreadGroup());
             var box = new RegionMailbox<String>(pool, 4, 8, 8)) {
            var task = box.submit(new RegionMailbox.Work<>() {
                public RegionMailbox.Location<String> capture() { return new RegionMailbox.Location<>("level",0,0); }
                public void compute() { throw problem; }
                public boolean commit() { throw new AssertionError("commit after error"); }
            });
            try {
                box.drain(false);
                throw new AssertionError("Swallowed VM error");
            } catch (InternalError ex) {
                check(ex == problem);
            }
            failed(task, problem);
        }
    }

    int run() throws InterruptedException {
        fatal();
        capturePolicy();
        for (var failure : List.of(new AssertionError("mod assertion"), new NoClassDefFoundError("mod dependency"),
                new IOException("checked mod exception"), new Throwable("direct mod throwable"))) {
            promise(failure);
            mailbox(failure, false);
            mailbox(failure, true);
            independent(failure);
        }
        System.out.println("PASS checked exceptions, direct Throwable, assertion and linkage errors across owner, worker and independent callbacks");
        return assertions;
    }
}

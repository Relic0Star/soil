package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

    private void promise(Error failure) {
        var promise = new RegionMailbox.Promise();
        promise.deliver(() -> { throw failure; });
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
        final Error failure;

        Wave(Error failure, boolean parallel, Function<RegionMailbox.Work<String>, RegionTask> submit) {
            this.failure = failure;
            for (int i=0; i<4; i++) {
                int phase = i;
                var task = submit.apply(new RegionMailbox.Work<>() {
                    public RegionMailbox.Location<String> capture() {
                        if (phase == 0) throw failure;
                        return new RegionMailbox.Location<>("level", phase*64, 0);
                    }
                    public void compute() {
                        if (phase == 1) throw failure;
                        if ((Thread.currentThread() != owner) == parallel) computed.incrementAndGet();
                    }
                    public boolean commit() {
                        if (phase == 2) throw failure;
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

    private void mailbox(Error failure, boolean parallel) {
        try (var pool = new BarrierPool("RF-Isolation", 2, owner.getThreadGroup());
             var box = new RegionMailbox<String>(pool, 4, 8, 8)) {
            var wave = new Wave(failure, parallel, box::submit);
            box.drain(parallel);
            wave.verify();
            check(box.pending() == 0 && box.status().contains("modErrors=3"));
        }
    }

    private void independent(Error failure) throws InterruptedException {
        try (var clocks = new IndependentRegions<String>(2, 4, 8, 8, owner.getThreadGroup())) {
            var wave = new Wave(failure, true, work -> clocks.submit(work, 1));
            clocks.drain();
            long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while (clocks.stats().ready() < 3 && System.nanoTime()-deadline < 0) Thread.sleep(1);
            check(clocks.stats().ready() == 3);
            clocks.drain();
            wave.verify();
            var stats = clocks.stats();
            check(stats.pending()==0 && stats.failed()==3 && stats.committed()==1);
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
        for (var failure : List.of(new AssertionError("mod assertion"), new NoClassDefFoundError("mod dependency"))) {
            promise(failure);
            mailbox(failure, false);
            mailbox(failure, true);
            independent(failure);
        }
        System.out.println("PASS mod assertion and linkage errors across owner, worker and independent callbacks");
        return assertions;
    }
}

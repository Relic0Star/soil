package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class MailboxTest {
    private final Thread owner = Thread.currentThread();
    private int checks;
    private void check(boolean condition) {
        if (Thread.currentThread() != owner || !condition) throw new AssertionError("Mailbox invariant");
        checks++;
    }
    private Outcome done(RegionTask t) {
        var future = t.result().toCompletableFuture();
        check(future.isDone());
        return future.join();
    }
    private abstract static class Job implements RegionMailbox.Work<String> {
        final int x;
        Job(int x) { this.x = x; }
        public RegionMailbox.Location<String> capture() { return new RegionMailbox.Location<>("main", x, 0); }
        public void compute() {}
        public boolean commit() { return true; }
    }
    private void cancelledBridge(BarrierPool pool) {
        try (var box = new RegionMailbox<String>(pool, 4, 4, 4)) {
            var left = box.submit(new Job(0) {});
            var right = box.submit(new Job(8) {});
            var bridge = box.submit(new Job(4) {});
            var far = box.submit(new Job(32) {
                public RegionMailbox.Location<String> capture() {
                    check(bridge.cancel());
                    return super.capture();
                }
            });
            box.drain(true);
            check(done(bridge) == Outcome.CANCELLED);
            for (var task : List.of(left, right, far)) check(done(task) == Outcome.COMMITTED);
            check(box.status().contains("modGroups=3 "));
        }
    }
    int run() throws Exception {
        try (var pool = new BarrierPool("RF-Mailbox", 3, owner.getThreadGroup());
             var box = new RegionMailbox<String>(pool, 4, 16, 10)) {
            cancelledBridge(pool);
            var captureOrder = new ArrayList<Integer>();
            var commitOrder = new ArrayList<Integer>();
            var tasks = new ArrayList<RegionTask>();
            var computed = new AtomicInteger();
            var threads = ConcurrentHashMap.<Thread>newKeySet();
            var barrier = new CyclicBarrier(3);
            for (int i = 0; i < 9; i++) {
                int id = i;
                tasks.add(box.submit(new Job((i % 3) * 32) {
                    public RegionMailbox.Location<String> capture() {
                        check(computed.get() == 0);
                        captureOrder.add(id);
                        return super.capture();
                    }
                    public void compute() {
                        if (id < 3) {
                            try { barrier.await(4, TimeUnit.SECONDS); }
                            catch (Exception e) { throw new AssertionError(e); }
                        }
                        computed.incrementAndGet();
                        threads.add(Thread.currentThread());
                    }
                    public boolean commit() {
                        check(computed.get() == 9);
                        commitOrder.add(id);
                        return true;
                    }
                }));
            }
            box.drain(true);
            check(!threads.contains(owner) && threads.size() == 3);
            check(commitOrder.size() == 9 && commitOrder.equals(captureOrder));
            for (var task : tasks) check(done(task) == Outcome.COMMITTED && !task.cancel());

            var cancelled = box.submit(new Job(0) {
                public RegionMailbox.Location<String> capture() { throw new AssertionError("Cancelled task ran"); }
            });
            check(cancelled.cancel() && !cancelled.cancel());
            var unavailable = box.submit(new Job(0) {
                public RegionMailbox.Location<String> capture() { return null; }
                public void compute() { throw new AssertionError("Unloaded task ran"); }
            });
            var stale = box.submit(new Job(0) { public boolean commit() { return false; } });
            var failCapture = box.submit(new Job(0) {
                public RegionMailbox.Location<String> capture() { throw new IllegalArgumentException("capture"); }
            });
            var failCompute = box.submit(new Job(120) {
                public void compute() { throw new IllegalStateException("compute"); }
                public boolean commit() { throw new AssertionError("Failed calculation committed"); }
            });
            var failCommit = box.submit(new Job(0) {
                public boolean commit() { throw new UnsupportedOperationException("commit"); }
            });
            var late = new AtomicReference<RegionTask>();
            late.set(box.submit(new Job(65) {
                public void compute() {
                    if (!late.get().cancel()) throw new AssertionError("Lost cancellation");
                }
                public boolean commit() { throw new AssertionError("Cancelled calculation committed"); }
            }));
            var nested = new AtomicReference<RegionTask>();
            var tail = box.submit(new Job(432) {
                public boolean commit() {
                    nested.set(box.submit(new Job(0) { public void compute() { check(true); } }));
                    return true;
                }
            });
            box.drain(true);
            check(done(cancelled) == Outcome.CANCELLED && done(late.get()) == Outcome.CANCELLED);
            check(done(unavailable) == Outcome.UNLOADED && done(stale) == Outcome.STALE);
            for (var failure : List.of(failCapture, failCompute, failCommit))
                check(failure.result().toCompletableFuture().isCompletedExceptionally());
            check(done(tail) == Outcome.COMMITTED);
            check(box.pending() == 1 && !nested.get().result().toCompletableFuture().isDone());
            box.drain(false);
            check(done(nested.get()) == Outcome.COMMITTED);
            var many = new ArrayList<RegionTask>();
            for (int i = 0; i < 16; i++) many.add(box.submit(new Job(i * 128) {
                public void compute() { check(true); }
            }));
            check(done(box.submit(new Job(123) {})) == Outcome.OVERLOADED);
            box.drain(false);
            check(box.pending() == 6);
            box.close();
            for (int i = 0; i < 16; i++) check(done(many.get(i)) == (i < 10 ? Outcome.COMMITTED : Outcome.STOPPED));
            check(done(box.submit(new Job(0) {})) == Outcome.STOPPED);
            check(box.status().contains("modErrors=3"));
            try (var concurrent = new RegionMailbox<String>(pool, 4, 5000, 257)) {
                var sent = new ConcurrentLinkedQueue<RegionTask>();
                var sources = Executors.newFixedThreadPool(4);
                var counter = new AtomicInteger();
                try {
                    for (int i = 0; i < 4; i++) sources.submit(() -> {
                        for (int n = 0; n < 1000; n++) sent.add(concurrent.submit(new Job(n * 20) {
                            public boolean commit() { check(true); counter.incrementAndGet(); return true; }
                        }));
                    });
                    sources.shutdown();
                    check(sources.awaitTermination(4, TimeUnit.SECONDS));
                } finally { sources.shutdownNow(); }
                while (concurrent.pending() > 0) concurrent.drain(true);
                check(counter.get() == 4000 && sent.size() == 4000);
                for (var task : sent) check(done(task) == Outcome.COMMITTED);
            }
        }
        System.out.println("PASS region task isolation, order, cancellation, bounded intake, stale targets, stop and 4,000 concurrent submissions");
        return checks;
    }
}

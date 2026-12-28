package dev.regionforge.core;

import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Exercises real pool threads, the owner handoff and recursive inline dispatch. */
final class WorkerScopeTest {
    private final WorkerScope<Object> scope = new WorkerScope<>();
    private final WorkerScope<String> other = new WorkerScope<>();
    private final Thread owner = Thread.currentThread();
    private final AtomicInteger assertions = new AtomicInteger();

    private void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
        assertions.incrementAndGet();
    }
    private static void await(CountDownLatch gate) {
        try {
            if (!gate.await(10, TimeUnit.SECONDS)) throw new AssertionError("concurrent workers");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
    private void outside() {
        check(scope.current() == null, "ordinary thread must see no lease");
        try {
            scope.run(this, () -> { throw new AssertionError("foreign thread ran a scoped job"); });
            throw new AssertionError("accepted a foreign thread");
        } catch (IllegalStateException expected) {
            check(scope.current() == null, "reject without publishing");
        }
    }
    private void parallel() {
        var gate = new OwnerGate();
        var entered = new CountDownLatch(4);
        var leases = List.of(new Object(), new Object(), new Object(), new Object());
        try (var pool = new BarrierPool("scope", 4, owner.getThreadGroup())) {
            gate.run(pool, leases, value -> {
                check(Thread.currentThread() != owner && pool.inWorker(), "worker lane");
                check(scope.current() == null, "new lane is clear");
                scope.run(value, () -> gate.read(value, item -> {
                    entered.countDown();
                    await(entered);
                    check(scope.current() == item && other.current() == null, "no cross-thread visibility");
                    Object answer = gate.call(() -> {
                        check(Thread.currentThread() == owner, "outside effect on owner");
                        check(scope.current() == null, "no worker lease on owner");
                        return item;
                    });
                    check(scope.current() == item && answer == item, "handoff resumes own lease");
                }));
                check(scope.current() == null, "cleared after reader");
            }, unused -> { throw new AssertionError("expected concurrent readers"); });
            check(gate.handoffs() == 4 && scope.current() == null, "four owner effects");
        }
    }
    private void reuse() {
        var worker = new AtomicReference<Thread>();
        var failure = new AssertionError("test failure");
        try (var pool = new BarrierPool("reuse", 1, owner.getThreadGroup())) {
            try {
                pool.run(List.of(1), unused -> {
                    worker.set(Thread.currentThread());
                    scope.run(this, () -> { throw failure; });
                });
                throw new AssertionError("lost lane failure");
            } catch (AssertionError expected) {
                check(expected == failure, "failure identity");
            }
            pool.run(List.of(1,2,3,4), unused -> {
                check(scope.current() == null && Thread.currentThread() == worker.get(), "no stale lease");
                var key = new Object();
                scope.run(key, () -> {
                    try {
                        scope.run(null, () -> { throw new AssertionError("null lease"); });
                        throw new AssertionError("null accepted");
                    } catch (NullPointerException expected) {
                        check(scope.current() == key, "null leaves parent intact");
                    }
                    try {
                        other.run("nested", () -> { throw new AssertionError("foreign key"); });
                        throw new AssertionError("foreign binding accepted");
                    } catch (IllegalStateException expected) {
                        check(scope.current() == key && other.current() == null, "identity isolation");
                    }
                    pool.run(List.of(1,2), index -> {
                        check(scope.current() == key, "inline parent");
                        var child = new Object();
                        try {
                            scope.run(child, () -> {
                                check(scope.current() == child, "inline child");
                                throw failure;
                            });
                        } catch (AssertionError expected) {
                            check(expected == failure && scope.current() == key, "restore after nested failure");
                        }
                    });
                    check(scope.current() == key, "parent survived both lanes");
                });
                check(scope.current() == null && other.current() == null, "end of lane");
            });
            pool.run(List.of(1), unused -> other.run("later", () -> {
                check("later".equals(other.current()) && scope.current() == null, "new binding after cleanup");
            }));
        }
    }
    int run() throws Exception {
        outside();
        var fake = new FutureTask<Void>(() -> { outside(); return null; });
        new Thread(fake, "RegionForge-Region-1").start();
        fake.get(10, TimeUnit.SECONDS);
        parallel();
        reuse();
        return assertions.get();
    }
    public static void main(String[] args) throws Exception {
        System.out.println("checks " + new WorkerScopeTest().run());
    }
}

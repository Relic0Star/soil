package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;
import java.util.function.*;

/**
 * A bounded number of lanes, never one thread per chunk. A barrier always
 * joins every accepted lane, including after an exception or interruption.
 * A running tick is never cancelled and replayed against a changed world.
 */
public final class BarrierPool implements AutoCloseable {
    public record Stats(long batches, long tasks, int peak, long nanos, long failures, int threads) {}
    private static final class Saturated extends RejectedExecutionException {}
    private final ThreadPoolExecutor executor;
    private final WorkerThreads threads;
    public long cpuNanos() { return threads.cpuNanos(); }
    private final int width;
    // A coordinator may run exclusive effects while every worker is waiting
    // for that same thread. Keep this role local to one pool, so unrelated
    // pools retain their own parallelism. Inline overflow restores its caller.
    private enum Role { CALLER, COORDINATOR, WORKER }
    private final ThreadLocal<Role> inside = new ThreadLocal<>();
    private final LongAdder batches = new LongAdder(), tasks = new LongAdder(), nanos = new LongAdder(), failures = new LongAdder();
    private final AtomicInteger peak = new AtomicInteger();
    private final Object lifecycle = new Object();
    private long inFlight;
    private boolean closing;

    public BarrierPool(String name, int width, ThreadGroup group) {
        if (width < 1 || width > 64) throw new IllegalArgumentException("Invalid worker count");
        this.width = width;
        threads = WorkerThreads.forBarrier(name, group);
        // A retiring last worker could fail to start its replacement with a lane already queued.
        executor = new ThreadPoolExecutor(width, width, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(4 * width), threads, (task, pool) -> { throw new Saturated(); });
    }

    public int width() { return width; }
    public boolean inWorker() { return inside.get() == Role.WORKER; }

    public <T> void run(List<T> jobs, Consumer<? super T> work) {
        run(jobs, work, () -> {});
    }

    /** Run a coordinator action after dispatch, before joining the workers. */
    public <T> void run(List<T> jobs, Consumer<? super T> work, Runnable coordinator) {
        run(jobs, work, coordinator, null, false);
    }

    /** Service synchronous owner requests until the last worker has left.
     * A worker may block on a request, so service starts before the join. */
    <T> void runServicing(List<T> jobs, Consumer<? super T> work, Runnable service) {
        run(jobs, work, () -> {}, Objects.requireNonNull(service), false);
    }

    <T> void runInline(List<T> jobs, Consumer<? super T> work) {
        // A visitor may submit to this pool again while the owner still
        // holds another pool's gate. Keep those nested jobs on this thread.
        run(jobs, work, () -> {}, null, true);
    }

    private <T> void run(List<T> jobs, Consumer<? super T> work, Runnable coordinator, Runnable service,
                         boolean forceInline) {
        Role previous = inside.get();
        if (previous == null) synchronized (lifecycle) {
            if (closing) throw new RejectedExecutionException("Pool closed");
            inFlight++;
        }
        try {
            // An empty coordinator or a list callback may still submit normal work.
            // A writer entering through runInline must stay local even in size().
            boolean caller = previous == null || previous == Role.CALLER;
            if (caller) inside.set(forceInline ? Role.COORDINATOR : Role.CALLER);
            final int count = jobs.size();
            if (count == 0) { coordinator.run(); return; }
            if (caller && !forceInline) {
                inside.set(Role.COORDINATOR);
                dispatch(jobs, count, work, coordinator, service);
                return;
            }
            // Match the outer barrier: a failure in the coordinator or in
            // one lane must not abandon the other accepted jobs. Only the
            // outer dispatch charges a failed batch to the pool statistics.
            var error = new Failures();
            try { coordinator.run(); }
            catch (Throwable t) { error.record(t); }
            for (T job : jobs) {
                try { work.accept(job); }
                catch (Throwable t) { error.record(t); }
            }
            if (error.first != null) error.rethrow();
        } finally {
            if (previous == null) {
                inside.remove();
                boolean stop;
                synchronized (lifecycle) { stop = --inFlight == 0 && closing; }
                if (stop) executor.shutdown();
            } else if (previous == Role.CALLER) inside.set(previous);
        }
    }

    private <T> void dispatch(List<T> jobs, int count, Consumer<? super T> work, Runnable coordinator, Runnable service) {
        final long start = System.nanoTime();
        final Thread owner = Thread.currentThread();
        final int lanes = Math.min(width, count);
        final CountDownLatch done = new CountDownLatch(lanes);
        // Each lane owns its first job. Small batches need no shared cursor
        // or final contended increment to discover that the queue is empty.
        final AtomicInteger cursor = lanes < count ? new AtomicInteger(lanes) : null;
        // No batch can improve the lifetime peak once it has no more lanes than that peak.
        final AtomicInteger active = peak.get() < lanes ? new AtomicInteger() : null;
        var error = new Failures();
        List<Runnable> overflow = null;
        batches.increment();
        for (int lane = 0; lane < lanes; lane++) {
            final int first = lane;
            // Thread creation may fail after execute queued this lane.
            var claimed = new AtomicBoolean();
            Runnable runner = () -> {
                if (!claimed.compareAndSet(false, true)) return;
                inside.set(Role.WORKER);
                try {
                    for (int i = first; i < count; i = cursor.getAndIncrement()) {
                        if (active != null) peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                        try {
                            work.accept(jobs.get(i));
                        } catch (Throwable t) {
                            error.record(t);
                        } finally {
                            if (active != null) active.decrementAndGet();
                            tasks.increment();
                        }
                        if (cursor == null) break;
                    }
                } finally {
                    if (Thread.currentThread() == owner) inside.set(Role.COORDINATOR);
                    else inside.remove();
                    done.countDown();
                    if (service != null && done.getCount() == 0) LockSupport.unpark(owner);
                }
            };
            try {
                if (threads.tryExecute(executor, runner)) continue;
            } catch (Throwable failure) {
                if (!(failure instanceof Saturated)) executor.remove(runner);
                if (executor.isShutdown()) {
                    error.record(failure);
                    if (claimed.compareAndSet(false, true)) done.countDown();
                    continue;
                }
                if (!(failure instanceof Saturated)) error.record(failure);
            }
            // Each lane owns its first job. Recover it only after the coordinator opens the gate.
            if (overflow == null) overflow = new ArrayList<>();
            overflow.add(runner);
        }
        try { coordinator.run(); }
        catch (Throwable t) { error.record(t); }
        if (overflow != null) overflow.forEach(Runnable::run);
        boolean interrupted = false;
        if (service != null) {
            boolean serviceFailed = false;
            while (done.getCount() > 0) {
                // A failure here must not release the caller while accepted
                // lanes still own live work. A later pump may be required to
                // unblock one of them. Bound repeated failures to one report.
                try { service.run(); }
                catch (Throwable t) {
                    if (!serviceFailed) error.record(t);
                    serviceFailed = true;
                }
                if (Thread.interrupted()) interrupted = true;
                // Nested server code may consume a permit. Bound the lost-wakeup case.
                if (done.getCount() > 0) LockSupport.parkNanos(this, 1_000_000L);
            }
        }
        for (;;) {
            try { done.await(); break; }
            catch (InterruptedException e) { interrupted = true; }
        }
        nanos.add(System.nanoTime() - start);
        if (interrupted) Thread.currentThread().interrupt();
        if (error.first != null) {
            failures.increment();
            error.rethrow();
        }
    }
    private static final class Failures {
        private Throwable first;
        private List<Throwable> later;

        synchronized void record(Throwable failure) {
            if (first == null) first = failure;
            else if (first != failure) {
                if (later == null) later = new ArrayList<>();
                later.add(failure);
            }
        }

        // addSuppressed locks the user's throwable. Only the caller may do that after joining.
        void rethrow() {
            if (later != null) for (var failure : later) first.addSuppressed(failure);
            if (first instanceof Error e) throw e;
            if (first instanceof RuntimeException re) throw re;
            throw new CompletionException(first);
        }
    }
    public Stats stats() {
        return new Stats(batches.sum(), tasks.sum(), peak.get(), nanos.sum(), failures.sum(), executor.getPoolSize());
    }

    @Override public void close() {
        if (inside.get() != null) throw new IllegalStateException("Cannot join a pool from its own active barrier");
        // The executor cannot see coordinators or overflow running on submitters.
        // Seal admission first. The last outer batch shuts it down after its join.
        boolean stop;
        synchronized (lifecycle) {
            closing = true;
            stop = inFlight == 0;
        }
        if (stop) executor.shutdown();
        boolean interrupted = false;
        while (!executor.isTerminated()) {
            try { executor.awaitTermination(1, TimeUnit.SECONDS); }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}

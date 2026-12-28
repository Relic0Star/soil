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
    private final ThreadPoolExecutor executor;
    private final WorkerThreads threads;
    public long cpuNanos() { return threads.cpuNanos(); }
    private final int width;
    // A coordinator may run exclusive effects while every worker is waiting
    // for that same thread. Keep this role local to one pool, so unrelated
    // pools retain their own parallelism. Inline overflow restores its caller.
    private enum Role { COORDINATOR, WORKER }
    private final ThreadLocal<Role> inside = new ThreadLocal<>();
    private final LongAdder batches = new LongAdder(), tasks = new LongAdder(), nanos = new LongAdder(), failures = new LongAdder();
    private final AtomicInteger peak = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean();

    public BarrierPool(String name, int width, ThreadGroup group) {
        if (width < 1 || width > 64) throw new IllegalArgumentException("Invalid worker count");
        this.width = width;
        threads = WorkerThreads.forBarrier(name, group);
        executor = new ThreadPoolExecutor(width, width, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(4 * width), threads, new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
    }

    public int width() { return width; }
    public boolean inWorker() { return inside.get() == Role.WORKER; }

    public <T> void run(List<T> jobs, Consumer<? super T> work) {
        run(jobs, work, () -> {});
    }

    /** Run a coordinator action after dispatch, before joining the workers. */
    public <T> void run(List<T> jobs, Consumer<? super T> work, Runnable coordinator) {
        run(jobs, work, coordinator, null);
    }

    /** Service synchronous owner requests until the last worker has left.
     * A worker may block on a request, so service starts before the join. */
    <T> void runServicing(List<T> jobs, Consumer<? super T> work, Runnable service) {
        run(jobs, work, () -> {}, Objects.requireNonNull(service));
    }

    private <T> void run(List<T> jobs, Consumer<? super T> work, Runnable coordinator, Runnable service) {
        if (closed.get()) throw new RejectedExecutionException("Pool closed");
        // The caller owns a stable list for the duration of this barrier.
        // Fix admission before dispatch so workers cannot extend the batch.
        final int count = jobs.size();
        if (count == 0) { coordinator.run(); return; }
        if (inside.get() != null) {
            // Match the outer barrier: a failure in the coordinator or in
            // one lane must not abandon the other accepted jobs. Only the
            // outer dispatch charges a failed batch to the pool statistics.
            var error = new AtomicReference<Throwable>();
            try { coordinator.run(); }
            catch (Throwable t) { record(error, t); }
            for (T job : jobs) {
                try { work.accept(job); }
                catch (Throwable t) { record(error, t); }
            }
            if (error.get() != null) rethrow(error.get());
            return;
        }
        inside.set(Role.COORDINATOR);
        try { dispatch(jobs, count, work, coordinator, service); }
        finally { inside.remove(); }
    }

    private <T> void dispatch(List<T> jobs, int count, Consumer<? super T> work, Runnable coordinator, Runnable service) {
        final long start = System.nanoTime();
        final Thread owner = Thread.currentThread();
        final int lanes = Math.min(width, count);
        final CountDownLatch done = new CountDownLatch(lanes);
        // Each lane owns its first job. Small batches need no shared cursor
        // or final contended increment to discover that the queue is empty.
        final AtomicInteger cursor = lanes < count ? new AtomicInteger(lanes) : null;
        final AtomicInteger active = new AtomicInteger();
        final AtomicReference<Throwable> error = new AtomicReference<>();
        List<Runnable> overflow = null;
        batches.increment();
        for (int lane = 0; lane < lanes; lane++) {
            final int first = lane;
            Runnable runner = () -> {
                inside.set(Role.WORKER);
                try {
                    for (int i = first; i < count; i = cursor.getAndIncrement()) {
                        int current = active.incrementAndGet();
                        peak.accumulateAndGet(current, Math::max);
                        try {
                            work.accept(jobs.get(i));
                        } catch (Throwable t) {
                            record(error, t);
                        } finally {
                            active.decrementAndGet();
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
                executor.execute(runner);
            } catch (RejectedExecutionException rejected) {
                // A busy pool applies backpressure. A closed pool cannot
                // accept new work, but we still wait for earlier lanes.
                if (closed.get()) { record(error, rejected); done.countDown(); }
                else {
                    // A lane can depend on a gate released by the coordinator.
                    // Inline work must wait until the coordinator has run.
                    if (overflow == null) overflow = new ArrayList<>();
                    overflow.add(runner);
                }
            } catch (Throwable t) {
                record(error, t);
                done.countDown();
            }
        }
        try { coordinator.run(); }
        catch (Throwable t) { record(error, t); }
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
                    if (!serviceFailed) record(error, t);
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
        if (error.get() != null) {
            failures.increment();
            rethrow(error.get());
        }
    }
    private static void rethrow(Throwable t) {
        if (t instanceof Error e) throw e;
        if (t instanceof RuntimeException re) throw re;
        throw new CompletionException(t);
    }
    private static void record(AtomicReference<Throwable> holder, Throwable t) {
        if (!holder.compareAndSet(null, t) && holder.get() != t) holder.get().addSuppressed(t);
    }
    public Stats stats() {
        return new Stats(batches.sum(), tasks.sum(), peak.get(), nanos.sum(), failures.sum(), executor.getPoolSize());
    }

    @Override public void close() {
        if (inside.get() != null) throw new IllegalStateException("Cannot join a pool from its own active barrier");
        if (!closed.compareAndSet(false, true)) return;
        executor.shutdown();
        boolean interrupted = false;
        while (!executor.isTerminated()) {
            try { executor.awaitTermination(1, TimeUnit.SECONDS); }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}

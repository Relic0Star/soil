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
    private final ThreadLocal<Boolean> inside = new ThreadLocal<>();
    private final LongAdder batches = new LongAdder(), tasks = new LongAdder(), nanos = new LongAdder(), failures = new LongAdder();
    private final AtomicInteger peak = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean();

    public BarrierPool(String name, int width, ThreadGroup group) {
        if (width < 1 || width > 64) throw new IllegalArgumentException("Invalid worker count");
        this.width = width;
        threads = new WorkerThreads(name, group);
        executor = new ThreadPoolExecutor(width, width, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(4 * width), threads, new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
    }

    public int width() { return width; }
    public boolean inWorker() { return inside.get() == Boolean.TRUE; }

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
        if (jobs.isEmpty()) { coordinator.run(); return; }
        if (inWorker()) {
            coordinator.run();
            jobs.forEach(work); // A recursive submit must not wait on itself.
            return;
        }
        final long start = System.nanoTime();
        final Thread owner = Thread.currentThread();
        final int lanes = Math.min(width, jobs.size());
        final CountDownLatch done = new CountDownLatch(lanes);
        final AtomicInteger cursor = new AtomicInteger(lanes), active = new AtomicInteger();
        final AtomicReference<Throwable> error = new AtomicReference<>();
        List<Runnable> overflow = null;
        batches.increment();
        for (int lane = 0; lane < lanes; lane++) {
            final int first = lane;
            Runnable runner = () -> {
                inside.set(true);
                try {
                    for (int i = first; i < jobs.size(); i = cursor.getAndIncrement()) {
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
                    }
                } finally {
                    inside.remove();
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
            while (done.getCount() > 0) {
                service.run();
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
            Throwable t = error.get();
            if (t instanceof Error e) throw e;
            if (t instanceof RuntimeException re) throw re;
            throw new CompletionException(t);
        }
    }
    private static void record(AtomicReference<Throwable> holder, Throwable t) {
        if (!holder.compareAndSet(null, t) && holder.get() != t) holder.get().addSuppressed(t);
    }
    public Stats stats() {
        return new Stats(batches.sum(), tasks.sum(), peak.get(), nanos.sum(), failures.sum(), executor.getPoolSize());
    }

    @Override public void close() {
        if (inWorker()) throw new IllegalStateException("Cannot join worker pool from its own worker");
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

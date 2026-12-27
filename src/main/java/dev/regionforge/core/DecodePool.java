package dev.regionforge.core;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** A bounded pipeline for detached input buffers. Backpressure and late reads
 * run synchronously on the calling I/O mailbox, never discard an open stream. */
public final class DecodePool implements AutoCloseable {
    private final ThreadPoolExecutor workers;
    private final WorkerThreads threads;
    public long cpuNanos() { return threads.cpuNanos(); }
    private final Executor completions;
    private final LongAdder decoded = new LongAdder(), inline = new LongAdder(), failed = new LongAdder();
    private final AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();

    public DecodePool(int width, ThreadGroup group, Executor completions) {
        if (width < 1 || width > 16) throw new IllegalArgumentException("Invalid decode workers");
        this.completions = completions;
        threads = new WorkerThreads("RegionForge-Decode", group);
        workers = new ThreadPoolExecutor(width, width, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(width * 2),
                threads, new ThreadPoolExecutor.AbortPolicy());
        workers.allowCoreThreadTimeOut(true);
    }

    public <T> CompletableFuture<T> submit(Callable<T> read) {
        var result = new CompletableFuture<T>();
        try {
            workers.execute(() -> {
                peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                Runnable notify;
                try { notify = decode(result, read); }
                finally { active.decrementAndGet(); decoded.increment(); }
                // Do not run arbitrary downstream mod callbacks on a bounded
                // decoder. A callback may itself wait for another read.
                try { completions.execute(notify); }
                catch (RejectedExecutionException closing) { notify.run(); }
            });
        } catch (RejectedExecutionException full) {
            inline.increment();
            decode(result, read).run();
        }
        return result;
    }
    private <T> Runnable decode(CompletableFuture<T> future, Callable<T> read) {
        try {
            T value = read.call();
            return () -> future.complete(value);
        } catch (Throwable failure) {
            failed.increment();
            return () -> future.completeExceptionally(failure);
        }
    }
    public String status() {
        return "chunkDecodes=" + decoded.sum() + " decodePeak=" + peak.get() + " decodeInline=" + inline.sum()
                + " decodeQueued=" + workers.getQueue().size() + " decodeErrors=" + failed.sum();
    }
    @Override public void close() {
        workers.shutdown();
        boolean interrupted = false;
        while (!workers.isTerminated()) {
            try { workers.awaitTermination(1, TimeUnit.SECONDS); }
            catch (InterruptedException ex) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}

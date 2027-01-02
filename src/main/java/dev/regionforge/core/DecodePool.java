package dev.regionforge.core;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** A bounded pipeline for detached input buffers. Backpressure and late reads
 * run synchronously on the calling I/O mailbox, never discard an open stream. */
public final class DecodePool implements AutoCloseable {
    private final ThreadPoolExecutor workers, recovery;
    private final Semaphore slots;
    private final AtomicInteger inlineOnly = new AtomicInteger();
    private final WorkerThreads threads;
    public long cpuNanos() { return threads.cpuNanos(); }
    private final Executor completions;
    private final LongAdder decoded = new LongAdder(), inline = new LongAdder(), failed = new LongAdder();
    private final AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();

    public DecodePool(int width, ThreadGroup group, Executor completions) {
        if (width < 1 || width > 16) throw new IllegalArgumentException("Invalid decode workers");
        this.completions = completions;
        threads = WorkerThreads.forDecode(group);
        // Let the executor claim real vacancies first. Never queue behind an unfinished constructor.
        var queue = new ArrayBlockingQueue<Runnable>(width * 2) {
            @Override public boolean offer(Runnable job) {
                return threads.decodersReady(width) && super.offer(job);
            }
        };
        workers = new ThreadPoolExecutor(width, width, 0, TimeUnit.MILLISECONDS, queue,
                threads, (job, pool) -> { throw new RejectedExecutionException(); }) {
            @Override protected void afterExecute(Runnable job, Throwable failure) {
                if (failure != null) threads.replacingDecoder();
            }
        };
        // A rejected publication keeps its place within the same active + queued limit.
        int capacity = 3 * width;
        slots = new Semaphore(capacity);
        var loader = Thread.currentThread().getContextClassLoader();
        recovery = new ThreadPoolExecutor(capacity, capacity, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity), job -> {
                    var t = new Thread(group, job, "RegionForge-Decode-Completion", 0L, false);
                    t.setDaemon(true);
                    t.setContextClassLoader(loader);
                    return t;
                });
        recovery.allowCoreThreadTimeOut(true);
    }

    public <T> CompletableFuture<T> submit(Callable<T> read) { return submit(read,null); }

    /** Optional preparation runs only on an admitted decoder, before the
     * result is published. An overflowing I/O mailbox only decodes. */
    public <T> CompletableFuture<T> submit(Callable<T> read, Consumer<? super T> prepare) {
        var result = new CompletableFuture<T>();
        if (threads.inDecoder() || inlineOnly.get() != 0 || !slots.tryAcquire()) return inline(result, read);
        var claimed = new AtomicBoolean();
        Runnable job = () -> {
            if (!claimed.compareAndSet(false, true)) return;
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            Runnable notify;
            try { notify = decode(result, read, prepare); }
            finally { active.decrementAndGet(); decoded.increment(); }
            try { completions.execute(notify); }
            catch (Throwable failure) {
                if (result.isDone()) slots.release();
                else recover(notify, failure);
                if (failure instanceof Error fatal) throw fatal;
                return;
            }
            slots.release();
        };
        Error fatal = null;
        try {
            workers.execute(job);
            return result;
        } catch (Throwable failure) {
            // A failed worker launch can leave this same buffer in the queue.
            workers.remove(job);
            if (failure instanceof Error error) fatal = error;
        }
        if (claimed.compareAndSet(false, true)) {
            slots.release();
            inline(result, read);
        }
        if (fatal != null) throw fatal;
        return result;
    }

    private <T> CompletableFuture<T> inline(CompletableFuture<T> result, Callable<T> read) {
        inline.increment();
        decode(result, read, null).run();
        return result;
    }

    // A listener can wait for a second read. Keep it off the bounded decoder.
    private void recover(Runnable notify, Throwable failure) {
        var once = new FutureTask<Void>(() -> {
            try { notify.run(); }
            finally { slots.release(); }
        }, null);
        try { recovery.execute(once); }
        catch (Throwable unavailable) {
            recovery.remove(once);
            // No dispatcher remains. A listener here must not queue its own nested read behind it.
            inlineOnly.incrementAndGet();
            try { once.run(); }
            finally { inlineOnly.decrementAndGet(); }
            if (unavailable instanceof Error fatal && !(failure instanceof Error)) {
                fatal.addSuppressed(failure);
                throw fatal;
            }
            if (failure != unavailable) failure.addSuppressed(unavailable);
        }
    }

    private <T> Runnable decode(CompletableFuture<T> future, Callable<T> read, Consumer<? super T> prepare) {
        try {
            T value = read.call();
            if (prepare!=null) prepare.accept(value);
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
        if (threads.inDecoder()) throw new IllegalStateException("Cannot join a decoder from its own worker or constructor");
        workers.shutdown();
        boolean interrupted = false;
        while (!workers.isTerminated()) {
            try { workers.awaitTermination(1, TimeUnit.SECONDS); }
            catch (InterruptedException ex) { interrupted = true; }
        }
        recovery.shutdown();
        if (interrupted) Thread.currentThread().interrupt();
    }
}

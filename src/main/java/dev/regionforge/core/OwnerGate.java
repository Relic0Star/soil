package dev.regionforge.core;

import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.*;
import java.util.function.*;

/**
 * A world owner can temporarily loan disjoint actors to several readers.
 * A reader can request an exclusive operation without waiting while holding
 * its read lock. The owner pumps only these requests, never its normal task
 * queue, and always services them with every reader stopped at a boundary.
 */
public final class OwnerGate {
    private final Thread owner = Thread.currentThread();
    private final boolean batched;
    private long rounds;
    private int peakBatch;

    public OwnerGate() { this(true); }
    public OwnerGate(boolean batched) { this.batched = batched; }
    public long rounds() { return rounds; }
    public int peakBatch() { return peakBatch; }
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);
    private final ConcurrentLinkedQueue<Request<?>> requests = new ConcurrentLinkedQueue<>();

    private static final class Request<T> {
        final Supplier<T> action;
        final CountDownLatch done = new CountDownLatch(1);
        T value;
        Throwable failure;
        Request<?> next;
        Request(Supplier<T> action) { this.action = java.util.Objects.requireNonNull(action); }
        void run() {
            try { value = action.get(); }
            catch (Throwable t) { failure = t; }
        }
        T get() throws InterruptedException {
            done.await();
            if (failure==null) return value;
            if (failure instanceof Error error) throw error;
            if (failure instanceof RuntimeException ex) throw ex;
            throw new CompletionException(failure);
        }
    }
    private final LongAdder handoffs = new LongAdder();

    public boolean onOwner() { return Thread.currentThread() == owner; }
    public long handoffs() { return handoffs.sum(); }

    public <T> void run(BarrierPool pool, List<T> jobs, Consumer<? super T> worker, Consumer<? super T> local) {
        if (!onOwner()) throw new IllegalStateException("Wrong owner");
        // A different pool cannot see this gate's outer barrier. Its readers
        // would wait for the write lock held by the caller joining them.
        if (lock.isWriteLockedByCurrentThread()) {
            pool.runInline(jobs, local);
            return;
        }
        if (lock.getReadHoldCount() != 0) throw new IllegalStateException("Cannot upgrade an owner read");
        pool.runServicing(jobs, job -> {
            // Recursive/overflow lanes can run on the coordinator. They must
            // never queue an operation and then wait for themselves.
            if (onOwner()) {
                lock.writeLock().lock();
                try { local.accept(job); }
                finally { lock.writeLock().unlock(); }
            } else {
                worker.accept(job);
            }
        }, this::service);
    }

    public <T> void read(T value, Consumer<? super T> action) {
        lock.readLock().lock();
        try { action.accept(value); }
        finally { lock.readLock().unlock(); }
    }

    // Reduce cache-line traffic on the shared read lock. A queued writer is
    // a hint to yield at the very next boundary. Even if the queue snapshot
    // misses the request, the fair lock is retaken at least every 16 visits.
    // Exclusivity still depends entirely on the read/write lock.
    <T> void readBatch(List<T> items, Consumer<? super T> action) {
        if (!batched) {
            for (T item : items) read(item,action);
            return;
        }
        var access = lock.readLock();
        var it = items.iterator();
        while (it.hasNext()) {
            access.lock();
            try {
                int left = 16;
                do { action.accept(it.next()); }
                while (--left > 0 && it.hasNext() && !lock.hasQueuedThreads());
            } finally { access.unlock(); }
        }
    }

    public <T> T call(Supplier<T> action) {
        if (lock.getReadHoldCount() != 1 || onOwner()) throw new IllegalStateException("Outside a region read");
        Request<T> pending = new Request<>(action);
        handoffs.increment();
        // Publish before releasing the lease. By the time the writer has
        // exclusive access every stopped reader's request is visible.
        requests.add(pending);
        lock.readLock().unlock();
        boolean interrupted = false;
        try {
            LockSupport.unpark(owner);
            for (;;) {
                try { return pending.get(); }
                catch (InterruptedException e) { interrupted = true; }
            }
        } finally {
            lock.readLock().lock();
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private void service() {
        if (requests.isEmpty()) return;
        // Only the owner drains this FIFO. Each request has been published
        // while holding a read lock, so once the writer enters there cannot
        // be a late arrival from that group. Run every effect in FIFO order
        // under the write lock, including after a failed effect. Only the
        // notification is deferred. No worker resumes a visitor unlocked.
        Request<?> first=null, last=null;
        int count=0;
        lock.writeLock().lock();
        try {
            Request<?> next;
            while ((next=requests.poll())!=null) {
                count++;
                if (batched) {
                    if (last==null) first=next;
                    else last.next=next;
                    last=next;
                }
                next.run();
                if (!batched) next.done.countDown();
            }
        } finally {
            lock.writeLock().unlock();
            for (var item=first;item!=null;item=item.next) item.done.countDown();
            rounds++;
            peakBatch=Math.max(peakBatch,count);
        }
    }
}

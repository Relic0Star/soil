package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Multiple producers and a single owner. Only immutable snapshot computation
 * is dispatched. No user callbacks, including completions, run under the lock.
 * Isolate runtime, assertion and linkage failures at the callback boundary.
 * Do not treat a VM failure, thread termination or a broken scheduler as a
 * recoverable mod callback failure.
 */
public final class RegionMailbox<D> implements AutoCloseable {
    public record Location<D>(D dimension, int chunkX, int chunkZ) {}
    public interface Work<D> {
        Location<D> capture(); // null if not loaded
        void compute();
        boolean commit(); // false if the target changed
    }
    static final class Handle implements RegionTask {
        final AtomicInteger phase = new AtomicInteger(); // open, cancelled, finalizing
        final CompletableFuture<Outcome> future = new CompletableFuture<>();
        @Override public boolean cancel() { return phase.compareAndSet(0, 1); }
        @Override public CompletionStage<Outcome> result() { return future.minimalCompletionStage(); }
        boolean open() { return phase.get() == 0; }
        boolean claim() { return phase.getAndSet(2) == 0; }
        void reject(Outcome result) { future.complete(claim() ? result : Outcome.CANCELLED); }
    }
    private static final class Entry<D> {
        final Handle handle = new Handle();
        final Work<D> work;
        boolean loaded;
        Throwable failure;
        Entry(Work<D> work) { this.work = work; }
        void compute() {
            if (handle.open()) {
                try { work.compute(); }
                catch (RuntimeException | AssertionError | LinkageError ex) { failure = ex; }
            }
        }
    }

    private final ArrayDeque<Entry<D>> queue = new ArrayDeque<>();
    private final int capacity, budget, cellChunks;
    private final BarrierPool pool;
    private volatile boolean closed;
    private final LongAdder committed = new LongAdder(), skipped = new LongAdder();
    private final LongAdder rejected = new LongAdder(), failed = new LongAdder(), groups = new LongAdder();

    public RegionMailbox(BarrierPool pool, int cellChunks, int capacity, int budget) {
        if (capacity < 1 || budget < 1 || budget > capacity || cellChunks < 1 || cellChunks > 1024)
            throw new IllegalArgumentException("Invalid queue limits");
        this.pool = Objects.requireNonNull(pool);
        this.cellChunks = cellChunks;
        this.capacity = capacity;
        this.budget = budget;
    }
    public static RegionTask stopped() {
        var ticket = new Handle();
        ticket.reject(Outcome.STOPPED);
        return ticket;
    }

    /** An internal owner-side promise. Only its cancellation handle is exposed to mods. */
    public static final class Promise {
        private final Handle handle = new Handle();
        public RegionTask task() { return handle; }
        public boolean open() { return handle.open(); }
        // Capture only the atomic phase, never the future, callbacks, job,
        // or target. Workers may read this token but cannot deliver a result.
        java.util.function.BooleanSupplier permit() {
            var state = handle.phase;
            return () -> state.get() == 0;
        }
        public void finish(Outcome status) { handle.reject(status); }
        public void fail(Throwable error) {
            Objects.requireNonNull(error);
            if (!handle.claim()) handle.future.complete(Outcome.CANCELLED);
            else handle.future.completeExceptionally(error);
        }
        public void deliver(Runnable effect) {
            if (!handle.claim()) { handle.future.complete(Outcome.CANCELLED); return; }
            try {
                effect.run();
                handle.future.complete(Outcome.COMMITTED);
            } catch (RuntimeException | AssertionError | LinkageError e) { handle.future.completeExceptionally(e); }
        }
    }
    public RegionTask submit(Work<D> work) {
        var entry = new Entry<>(Objects.requireNonNull(work));
        Outcome reason;
        synchronized (queue) {
            if (closed) reason = Outcome.STOPPED;
            else if (queue.size() >= capacity) reason = Outcome.OVERLOADED;
            else {
                queue.addLast(entry);
                return entry.handle;
            }
        }
        rejected.increment();
        entry.handle.reject(reason);
        return entry.handle;
    }
    /** Called at a tick boundary. Work submitted from callbacks waits for another tick. */
    public void drain(boolean parallel) {
        List<Entry<D>> wave;
        synchronized (queue) {
            if (queue.isEmpty() || closed) return;
            int count = Math.min(budget, queue.size());
            wave = new ArrayList<>(count);
            for (int i = 0; i < count; i++) wave.add(queue.removeFirst());
        }
        try {
            var plans = new LinkedHashMap<D, RegionPlan<Entry<D>>>();
            for (var entry : wave) {
                if (!entry.handle.open()) continue;
                Location<D> target;
                try { target = entry.work.capture(); }
                catch (RuntimeException | AssertionError | LinkageError ex) { entry.failure = ex; continue; }
                if (target == null) continue;
                entry.loaded = true;
                plans.computeIfAbsent(target.dimension(), k -> new RegionPlan<>(cellChunks))
                        .add(target.chunkX(), target.chunkZ(), 1, entry);
            }
            var regions = new ArrayList<RegionPlan.Group<Entry<D>>>();
            for (var plan : plans.values()) regions.addAll(plan.seal());
            if (parallel && pool.width() > 1 && regions.size() > 1) {
                regions.sort(Comparator.<RegionPlan.Group<Entry<D>>>comparingLong(RegionPlan.Group::weight).reversed());
                groups.add(regions.size());
                pool.run(regions, group -> group.items().forEach(Entry::compute));
            } else {
                for (var entry : wave) if (entry.loaded) entry.compute();
            }
            for (var entry : wave) finish(entry);
        } catch (RuntimeException | Error fatal) {
            // Avoid leaving a mod waiting forever after an infrastructure failure.
            for (var entry : wave) {
                entry.handle.claim();
                entry.handle.future.completeExceptionally(fatal);
            }
            throw fatal;
        }
    }
    private void finish(Entry<D> entry) {
        var ticket = entry.handle;
        Outcome outcome;
        try {
            if (!ticket.claim()) outcome = Outcome.CANCELLED;
            else if (closed) outcome = Outcome.STOPPED;
            else if (entry.failure != null) {
                failed.increment();
                ticket.future.completeExceptionally(entry.failure);
                return;
            } else if (!entry.loaded) outcome = Outcome.UNLOADED;
            else outcome = entry.work.commit() ? Outcome.COMMITTED : Outcome.STALE;
        } catch (RuntimeException | AssertionError | LinkageError ex) {
            failed.increment();
            ticket.future.completeExceptionally(ex);
            return;
        }
        if (outcome == Outcome.COMMITTED) committed.increment();
        else skipped.increment();
        ticket.future.complete(outcome);
    }
    public int pending() { synchronized (queue) { return queue.size(); } }
    public String status() {
        return "modPending=" + pending() + " modGroups=" + groups.sum() + " modCommitted=" + committed.sum()
                + " modSkipped=" + skipped.sum() + " modRejected=" + rejected.sum() + " modErrors=" + failed.sum();
    }
    @Override public void close() {
        List<Entry<D>> rest;
        synchronized (queue) {
            if (closed) return;
            closed = true;
            rest = new ArrayList<>(queue);
            queue.clear();
        }
        for (var entry : rest) entry.handle.reject(Outcome.STOPPED);
    }
}

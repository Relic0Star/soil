package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

/**
 * Multiple producers and a single owner. Only immutable snapshot computation
 * is dispatched. No user callbacks, including completions, run under the lock.
 * JVM callbacks from other languages can also throw checked exceptions.
 * Do not treat a VM failure, thread termination or a broken scheduler as a
 * recoverable mod callback failure.
 */
public final class RegionMailbox<D> implements AutoCloseable {
    // JVM callbacks can throw Throwable directly, outside both Exception and Error.
    public static void rethrowFatal(Throwable problem) {
        if (problem instanceof Error fatal && !(fatal instanceof AssertionError || fatal instanceof LinkageError))
            throw fatal;
    }

    public record Location<D>(D dimension, int chunkX, int chunkZ) {}
    public interface Work<D> {
        Location<D> capture(); // null if not loaded
        void compute();
        boolean commit(); // false if the target changed
    }
    static final class Handle implements RegionTask {
        final AtomicInteger phase = new AtomicInteger(); // open, cancelled, finalizing
        final CompletableFuture<Outcome> future = new CompletableFuture<>();
        // A completed handle must never retain a scheduler, lane or target.
        private final Queue<AtomicInteger> cancellations;
        Handle() { this(null); }
        Handle(Queue<AtomicInteger> cancellations) { this.cancellations = cancellations; }
        @Override public boolean cancel() {
            if (!phase.compareAndSet(0, 1)) return false;
            if (cancellations != null) cancellations.add(phase);
            return true;
        }
        @Override public CompletionStage<Outcome> result() { return future.minimalCompletionStage(); }
        boolean open() { return phase.get() == 0; }
        boolean claim() { return phase.getAndSet(2) == 0; }
        // A throwing commit has already claimed its ticket, but its future
        // still needs the failure. Preserve cancellations won before the abort.
        void abort(Throwable failure) {
            if (phase.getAndSet(2) == 1) future.complete(Outcome.CANCELLED);
            else future.completeExceptionally(failure);
        }
        // A second terminal request can arrive synchronously from within
        // the first effect. It must not overwrite an already claimed result.
        boolean beginDelivery(Runnable onCancel) {
            int previous = phase.getAndSet(2);
            if (previous == 1) {
                try { if (onCancel != null) onCancel.run(); }
                finally { future.complete(Outcome.CANCELLED); }
            }
            return previous == 0;
        }
        void reject(Outcome result) { if (beginDelivery(null)) future.complete(result); }
    }
    private static final class Entry<D> {
        final Handle handle = new Handle();
        final Work<D> work;
        Location<D> target;
        Throwable failure;
        Entry(Work<D> work) { this.work = work; }
        void compute() {
            if (handle.open()) {
                try { work.compute(); }
                catch (Throwable ex) { rethrowFatal(ex); failure = ex; }
            }
        }
    }

    private final ArrayDeque<Entry<D>> queue = new ArrayDeque<>();
    private final int capacity, budget, cellChunks;
    private final BarrierPool pool;
    private volatile boolean closed;
    private boolean draining; // guarded by queue, even across synchronous completion callbacks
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
            if (handle.beginDelivery(null)) handle.future.completeExceptionally(error);
        }
        public void deliver(Runnable effect) { deliver(effect, null); }
        // Account for cancellation at the claim, before synchronous completion listeners run.
        public void deliver(Runnable effect, Runnable onCancel) {
            if (!handle.beginDelivery(onCancel)) return;
            try {
                effect.run();
                handle.future.complete(Outcome.COMMITTED);
            } catch (Throwable ex) {
                handle.future.completeExceptionally(ex);
                rethrowFatal(ex);
            }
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
    public void drain(boolean parallel) { drain(() -> parallel); }
    public void drain(BooleanSupplier parallel) {
        Objects.requireNonNull(parallel);
        List<Entry<D>> wave;
        synchronized (queue) {
            if (queue.isEmpty() || closed || draining) return;
            int count = Math.min(budget, queue.size());
            wave = new ArrayList<>(count);
            for (int i = 0; i < count; i++) wave.add(queue.removeFirst());
            draining = true;
        }
        try {
            // Capture can run commands. A wave needs permission both at entry and at dispatch.
            boolean canGroup = wave.size() > 1 && pool.width() > 1 && parallel.getAsBoolean();
            capture(wave);
            if (!closed) {
                var regions = canGroup ? plan(wave) : List.<RegionPlan.Group<Entry<D>>>of();
                boolean dispatch = regions.size() > 1 && !closed && parallel.getAsBoolean();
                if (dispatch && !closed) {
                    groups.add(regions.size());
                    pool.run(regions, group -> compute(group.items()));
                } else compute(wave);
            }
            for (var entry : wave) finish(entry);
        } catch (Throwable fatal) {
            // Avoid leaving a mod waiting forever after an infrastructure failure.
            for (var entry : wave) entry.handle.abort(fatal);
            throw fatal;
        } finally {
            List<Entry<D>> rest;
            synchronized (queue) {
                draining = false;
                rest = closed ? detachPending() : List.of();
            }
            for (var entry : rest) entry.handle.reject(Outcome.STOPPED);
        }
    }
    private void capture(List<Entry<D>> wave) {
        for (var entry : wave) {
            if (closed) break;
            if (!entry.handle.open()) continue;
            try {
                var target = entry.work.capture();
                if (entry.handle.open()) entry.target = target;
            } catch (Throwable ex) { rethrowFatal(ex); entry.failure = ex; }
        }
    }
    private void compute(List<Entry<D>> entries) {
        for (var entry : entries) {
            if (closed) break;
            if (entry.target != null) entry.compute();
        }
    }

    // Any cell touching the first occupied cell shares its owner, including
    // diagonal neighbors. Only a different dimension or a more distant cell
    // can require another lane. Use long differences at signed boundaries.
    private List<RegionPlan.Group<Entry<D>>> plan(List<Entry<D>> wave) {
        Location<D> first = null;
        int cx = 0, cz = 0;
        for (var entry : wave) {
            var pos = entry.target;
            // A later capture can cancel a bridge between two independent cells.
            if (pos == null || !entry.handle.open()) continue;
            int x = Math.floorDiv(pos.chunkX(), cellChunks);
            int z = Math.floorDiv(pos.chunkZ(), cellChunks);
            if (first == null) {
                first = pos;
                cx = x;
                cz = z;
            } else if (!Objects.equals(first.dimension(), pos.dimension())
                    || Math.abs((long)x - cx) > 1 || Math.abs((long)z - cz) > 1) {
                return group(wave, first.dimension());
            }
        }
        return List.of();
    }

    private List<RegionPlan.Group<Entry<D>>> group(List<Entry<D>> wave, D dimension) {
        var primary = new RegionPlan<Entry<D>>(cellChunks);
        LinkedHashMap<D, RegionPlan<Entry<D>>> others = null;
        for (var entry : wave) {
            var pos = entry.target;
            if (pos == null || !entry.handle.open()) continue;
            var region = primary;
            if (!Objects.equals(dimension, pos.dimension())) {
                if (others == null) others = new LinkedHashMap<>();
                region = others.computeIfAbsent(pos.dimension(), k -> new RegionPlan<>(cellChunks));
            }
            region.add(pos.chunkX(), pos.chunkZ(), 1, entry);
        }
        // seal() already returns the groups in descending weight order.
        if (others == null) return primary.seal();
        var regions = new ArrayList<>(primary.seal());
        for (var other : others.values()) regions.addAll(other.seal());
        regions.sort(Comparator.<RegionPlan.Group<Entry<D>>>comparingLong(RegionPlan.Group::weight).reversed());
        return regions;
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
            } else if (entry.target == null) outcome = Outcome.UNLOADED;
            else outcome = entry.work.commit() ? Outcome.COMMITTED : Outcome.STALE;
        } catch (Throwable ex) {
            rethrowFatal(ex);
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
    // The queue lock is held only while taking ownership of the remaining entries.
    private List<Entry<D>> detachPending() {
        if (queue.isEmpty()) return List.of();
        var rest = new ArrayList<>(queue);
        queue.clear();
        return rest;
    }
    @Override public void close() {
        List<Entry<D>> rest;
        synchronized (queue) {
            if (closed) return;
            closed = true;
            // A worker may close its own mailbox. The draining owner will finish
            // the wave and any queued callbacks after the workers have joined.
            if (draining) return;
            rest = detachPending();
        }
        for (var entry : rest) entry.handle.reject(Outcome.STOPPED);
    }
}

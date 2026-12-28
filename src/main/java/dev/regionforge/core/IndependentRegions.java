package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

/**
 * Non-blocking, per-cell clocks for detached state. There is no group join.
 * The server owns capture/commit. CPU work never holds the scheduler lock.
 * Region tasks have a single outstanding entry, including while in flight.
 * Neighbouring cells cannot execute at the same time on this scheduler.
 */
public final class IndependentRegions<D> implements AutoCloseable {
    public record Key<D>(D dimension, int x, int z) {}
    public record Snapshot<D,S>(Key<D> key, long generation, long ticks, S value,
                                 boolean attached, Throwable failure) {}
    public record Residents(int attached, long ticks, long migrations, long stale, long failed, long rejected) {}
    public record View<D>(Key<D> key, long ticks, long workNanos, long longestNanos, int queued, boolean running) {}
    public record Stats(long pulses, long steps, long committed, long skipped, long failed, long rejected,
                        int pending, int ready, int cells, int running, int peak, long conflicts, long longestNanos) {}
    public static final int MAX_STEPS = 72_000;
    private static final long PERIOD = 50_000_000L;
    private static final int MAX_SLICE = 256;
    private static final Runnable[] NO_MEMBERS = new Runnable[0];
    private final Object lock = new Object();
    private final Thread owner = Thread.currentThread();
    private final ScheduledThreadPoolExecutor executor;
    private final WorkerThreads threads;
    public long cpuNanos() { return threads.cpuNanos(); }
    private final int capacity, budget, cellSize;
    private final Map<Key<D>, Lane> lanes = new HashMap<>();
    private final Set<Key<D>> active = new HashSet<>();
    // Only a turn that can actually run reserves its immediate neighbours.
    // Each parked lane registers with just one blocker, with no retry timer.
    private final Set<Key<D>> reservations = new HashSet<>();
    // A cell passed repeatedly between active neighbours can otherwise
    // starve. A turn lasts at most one extra target period before expiry
    // becomes runnable. It never holds a worker or depends on an owner tick.
    private final Set<Key<D>> yielding = new HashSet<>();
    private int parked;
    private long handoffs, yieldWindows, yieldExpired;
    private final Set<Entry> live = new LinkedHashSet<>();
    private final Set<Resident<?>> residents = new LinkedHashSet<>();
    private long residentTicks, migrations, stale, residentFailures, residentRejected;
    private final ArrayDeque<Entry> incoming = new ArrayDeque<>(), completed = new ArrayDeque<>();
    private final LinkedHashMap<Key<D>, View<D>> history = new LinkedHashMap<>(32, .75f, true);
    private long pulses, steps, committed, skipped, failed, rejected, conflicts, longest;
    private int peak;
    private boolean enabled, closed;
    private boolean draining; // only the owner calls drain()
    private volatile boolean terminated;
    // A stop fences all unstarted entries in one write, before the first
    // completion listener runs. Re-enabling never revives an old wave.
    private volatile long stopGeneration;

    private final class Entry {
        final RegionMailbox.Handle handle = new RegionMailbox.Handle();
        final RegionMailbox.Work<D> work;
        int remaining;
        boolean loaded;
        Throwable failure;
        Entry(RegionMailbox.Work<D> work, int count) { this.work = work; remaining = count; }
    }

    private final class Lane {
        final Key<D> key;
        final ArrayDeque<Entry> waiting = new ArrayDeque<>();
        private final Set<Runnable> members = new LinkedHashSet<>();
        // The scheduler lock guards construction and invalidation. A worker
        // keeps its immutable array until the end of its pulse. Each binding
        // still checks the current generation before invoking user code.
        private Runnable[] roster = NO_MEMBERS;
        void add(Runnable binding) { members.add(binding); roster = null; }
        void remove(Runnable binding) { members.remove(binding); roster = null; }
        Runnable[] snapshot() {
            if (roster == null)
                roster = members.isEmpty() ? NO_MEMBERS : members.toArray(new Runnable[members.size()]);
            return roster;
        }
        ScheduledFuture<?> wakeup;
        Lane blocker;
        ArrayList<Lane> followers;
        long ticket, waitingSince;
        int redirects;
        long window;
        ScheduledFuture<?> expiry;
        long next, ticks, cost, worst;
        boolean busy;
        Lane(Key<D> key) { this.key = key; }
        View<D> view() { return new View<>(key, ticks, cost, worst, waiting.size() + members.size(), busy); }
        void kick() {
            if (!busy && wakeup == null && blocker == null) schedule(0);
        }
        void schedule(long delay) {
            wakeup = executor.schedule(() -> pulse(this), Math.max(0L, delay), TimeUnit.NANOSECONDS);
        }
    }

    private Key<D> cell(RegionMailbox.Location<D> pos) {
        return new Key<>(Objects.requireNonNull(pos.dimension()),
                Math.floorDiv(pos.chunkX(), cellSize), Math.floorDiv(pos.chunkZ(), cellSize));
    }

    /**
     * A persistent, single-writer regional state machine. The input and output
     * must be immutable values, never live game objects. A relocation fences
     * every earlier binding, even an A -> B -> A move during one slow step.
     * The caller never joins a worker and an actor cannot run twice in parallel.
     */
    public final class Resident<S> implements AutoCloseable {
        private final UnaryOperator<S> step;
        private final int limit;
        private final BooleanSupplier permitted;
        private volatile Snapshot<D,S> published;
        private Lane lane;
        private Runnable binding;
        private boolean computing, hasRun, transferred;
        // Only the owner pauses or binds a resident. A worker may retire it,
        // in which case the volatile publication is always terminal.
        private boolean paused;
        private long lastStart;

        private Resident(Key<D> key, S initial, UnaryOperator<S> step, int limit, BooleanSupplier permitted) {
            this.permitted = permitted;
            this.limit = limit;
            this.step = Objects.requireNonNull(step);
            bind(key, 1, 0, Objects.requireNonNull(initial));
        }

        // Everything except reading a publication and performing the pure step
        // is serialized by the scheduler lock. Publishing is the linearization
        // point for both a successful step and a change of ownership.
        private void bind(Key<D> key, long generation, long ticks, S value) {
            paused = false;
            lane = lanes.computeIfAbsent(key, Lane::new);
            binding = () -> advance(generation);
            lane.add(binding);
            published = new Snapshot<>(key, generation, ticks, value, true, null);
            lane.kick();
        }

        private void advance(long generation) {
            Snapshot<D,S> before;
            synchronized (lock) {
                before = published;
                if (!before.attached() || before.generation() != generation || computing || closed || !enabled) return;
                // A slow owner must not let cancelled simulations keep
                // entering user operators on an independent clock.
                if (permitted != null && !permitted.getAsBoolean()) { detach(null); return; }
                long now = System.nanoTime();
                if (transferred && hasRun && now - lastStart < PERIOD) return;
                lastStart = now;
                hasRun = computing = true;
                transferred = false;
            }
            S next = null;
            Throwable error = null;
            try { next = Objects.requireNonNull(step.apply(before.value()), "Null resident state"); }
            catch (Throwable t) { error = t; }
            synchronized (lock) {
                computing = false;
                if (published != before || closed || !enabled) { stale++; return; }
                if (permitted != null && !permitted.getAsBoolean()) { detach(null); return; }
                if (error != null) {
                    residentFailures++;
                    detach(error);
                    return;
                }
                long tick = before.ticks() + 1;
                residentTicks++;
                // Readers take no lock. Publish the final value and retirement
                // together so the last step is never seen as still attached.
                if (limit != 0 && tick == limit) retireBinding(before, tick, next, null);
                else published = new Snapshot<>(before.key(), generation, tick, next, true, null);
            }
        }

        public Snapshot<D,S> snapshot() { return published; }

        private void unlink() {
            if (lane == null) return;
            lane.remove(binding);
            if (!lane.busy && lane.members.isEmpty() && lane.waiting.isEmpty()) {
                if (lane.wakeup != null) lane.wakeup.cancel(false);
                retire(lane);
            }
        }

        /**
         * Fence an in-flight step without detaching or giving up the slot.
         * A subsequent move (including to the same key) resumes this resident.
         * Computing stays set until any old call returns, so one pure operator
         * cannot be entered twice concurrently across an unload/rebind.
         */
        public void pause() {
            checkOwner();
            synchronized (lock) {
                var old = published;
                if (!old.attached() || lane == null) return;
                paused = true;
                unlink();
                lane = null;
                binding = null;
                published = new Snapshot<>(old.key(), old.generation()+1, old.ticks(), old.value(), true, null);
            }
        }

        /** Only the world owner can change the routing table. */
        public boolean move(RegionMailbox.Location<D> position) {
            checkOwner();
            // Routing is polled every owner tick. Avoid allocating a key or
            // contending with other cells when there is no ownership change.
            D dimension = Objects.requireNonNull(position.dimension());
            var seen = published;
            if (!seen.attached()) return false;
            var current = seen.key();
            if (!paused && current.x() == Math.floorDiv(position.chunkX(), cellSize)
                    && current.z() == Math.floorDiv(position.chunkZ(), cellSize)
                    && current.dimension().equals(dimension)) return false;
            Key<D> target = cell(position);
            synchronized (lock) {
                var old = published;
                if (!old.attached() || (lane != null && old.key().equals(target))) return false;
                unlink();
                transferred = true;
                bind(target, old.generation() + 1, old.ticks(), old.value());
                migrations++;
                return true;
            }
        }

        private void detach(Throwable error) {
            var old = published;
            if (old.attached()) retireBinding(old, old.ticks(), old.value(), error);
        }

        private void retireBinding(Snapshot<D,S> old, long ticks, S value, Throwable error) {
            unlink();
            residents.remove(this);
            lane = null;
            binding = null;
            published = new Snapshot<>(old.key(), old.generation() + 1, ticks, value, false, error);
        }

        @Override public void close() {
            checkOwner();
            synchronized (lock) { detach(null); }
        }
    }

    /** Reserve a resident slot. There is a separate bounded quota for transient work. */
    public <S> Optional<Resident<S>> attach(RegionMailbox.Location<D> position, S initial, UnaryOperator<S> step) {
        return reserve(position, initial, step, 0, null);
    }

    /** Detach after publishing exactly count accepted steps, independent of owner polling. */
    public <S> Optional<Resident<S>> simulate(RegionMailbox.Location<D> position, S initial,
                                             UnaryOperator<S> step, int count) {
        return simulate(position, initial, step, count, null);
    }

    /** A target-bound task can be cancelled between owner polls. Its result
     * and all completion listeners are still delivered only by the owner. */
    public <S> Optional<Resident<S>> simulate(RegionMailbox.Location<D> position, S initial,
                                             UnaryOperator<S> step, int count, RegionMailbox.Promise promise) {
        if (count < 1 || count > MAX_STEPS) throw new IllegalArgumentException("Invalid resident step count");
        return reserve(position, initial, step, count, promise == null ? null : promise.permit());
    }

    private <S> Optional<Resident<S>> reserve(RegionMailbox.Location<D> position, S initial,
                                            UnaryOperator<S> step, int limit, BooleanSupplier permitted) {
        checkOwner();
        var key = cell(position);
        synchronized (lock) {
            if (!enabled || closed || residents.size() >= capacity) {
                residentRejected++;
                return Optional.empty();
            }
            var resident = new Resident<S>(key, initial, step, limit, permitted);
            residents.add(resident);
            return Optional.of(resident);
        }
    }

    public Residents residents() {
        synchronized (lock) {
            return new Residents(residents.size(), residentTicks, migrations, stale, residentFailures, residentRejected);
        }
    }

    public IndependentRegions(int workers, int cellSize, int capacity, int budget, ThreadGroup group) {
        if (workers < 1 || workers > 32 || cellSize < 1 || cellSize > 1024 || capacity < 1
                || budget < 1 || budget > capacity) throw new IllegalArgumentException("Invalid regional clock limits");
        this.cellSize = cellSize;
        this.capacity = capacity;
        this.budget = budget;
        threads = new WorkerThreads("RegionForge-Clock", group);
        executor = new ScheduledThreadPoolExecutor(workers, threads);
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        enabled = true;
    }

    public RegionTask submit(RegionMailbox.Work<D> work, int count) {
        if (count < 1 || count > MAX_STEPS) throw new IllegalArgumentException("Invalid number of regional steps");
        var entry = new Entry(Objects.requireNonNull(work), count);
        Outcome reason;
        synchronized (lock) {
            if (!enabled || closed) reason = Outcome.STOPPED;
            else if (live.size() >= capacity) reason = Outcome.OVERLOADED;
            else {
                live.add(entry);
                incoming.addLast(entry);
                return entry.handle;
            }
            rejected++;
        }
        entry.handle.reject(reason);
        return entry.handle;
    }

    /** Never wait for a worker. Each owner pass has separate intake and completion budgets. */
    public void drain() {
        checkOwner();
        if (draining) return;
        draining = true;
        try { drainOnce(); }
        finally { draining = false; }
    }

    private void drainOnce() {
        List<Entry> finish, start;
        long generation;
        synchronized (lock) {
            if (!enabled || closed || (incoming.isEmpty() && completed.isEmpty())) return;
            generation = stopGeneration;
            finish = completed.isEmpty() ? List.of() : new ArrayList<>(Math.min(budget, completed.size()));
            start = incoming.isEmpty() ? List.of() : new ArrayList<>(Math.min(budget, incoming.size()));
            for (int i = 0; i < budget && !completed.isEmpty(); i++) finish.add(completed.removeFirst());
            for (int i = 0; i < budget && !incoming.isEmpty(); i++) start.add(incoming.removeFirst());
        }
        int delivered = 0, started = 0;
        try {
            while (delivered < finish.size() && generation == stopGeneration)
                finish(finish.get(delivered++));
            // Only the owner can invalidate an admitted entry. Cancellation
            // changes its token but keeps its slot until a terminal result.
            while (started < start.size() && generation == stopGeneration)
                capture(start.get(started++), generation);
        } catch (RuntimeException | Error fatal) {
            // The failing callback is never replayed. Put only untouched
            // entries ahead of work submitted during the failed owner pass.
            synchronized (lock) {
                if (generation == stopGeneration) {
                    for (int i = finish.size()-1; i >= delivered; i--) completed.addFirst(finish.get(i));
                    for (int i = start.size()-1; i >= started; i--) incoming.addFirst(start.get(i));
                }
            }
            throw fatal;
        }
    }

    private void capture(Entry entry, long generation) {
        Key<D> key = null;
        try {
            if (entry.handle.open()) {
                try {
                    var target = entry.work.capture();
                    if (target != null && entry.handle.open()) key = cell(target);
                } catch (RuntimeException | AssertionError | LinkageError ex) { entry.failure = ex; }
            }
            if (generation != stopGeneration) return;
            if (key == null) { finish(entry); return; }
            entry.loaded = true;
            synchronized (lock) {
                Lane lane = lanes.computeIfAbsent(key, Lane::new);
                lane.waiting.addLast(entry);
                try { lane.kick(); }
                catch (RuntimeException | Error problem) {
                    lane.waiting.removeLast();
                    throw problem;
                }
            }
        } catch (RuntimeException | Error fatal) {
            boolean removed;
            synchronized (lock) {
                removed = live.remove(entry);
                if (removed) failed++;
            }
            if (removed) {
                if (entry.handle.claim()) entry.handle.future.completeExceptionally(fatal);
                else entry.handle.future.complete(Outcome.CANCELLED);
            }
            throw fatal;
        }
    }

    private Lane neighbour(Key<D> key, Set<Key<D>> occupied) {
        if (occupied.isEmpty()) return null;
        for (var other : occupied) {
            if (Objects.equals(key.dimension(), other.dimension()) && Math.abs((long)key.x()-other.x()) <= 1
                    && Math.abs((long)key.z()-other.z()) <= 1) return lanes.get(other);
        }
        return null;
    }

    // A-X-B: A and B can overlap each other indefinitely. After X has
    // waited a period AND changed running blockers twice, let the active
    // neighbours finish without immediately admitting another neighbour.
    // A lone blocked A never prevents B from running. If the last active
    // neighbour stalls, one timeout releases the courtesy waiters. There is
    // no retry loop and two adjacent cells cannot both open a window.
    private void beginYield(Lane lane) {
        long id = ++yieldWindows;
        lane.window = id;
        lane.redirects = 0;
        yielding.add(lane.key);
        lane.expiry = executor.schedule(() -> {
            synchronized (lock) {
                if (lane.expiry == null || lane.window != id) return;
                lane.expiry = null;
                yielding.remove(lane.key);
                yieldExpired++;
                handoff(lane);
            }
        }, PERIOD, TimeUnit.NANOSECONDS);
    }

    private void endYield(Lane lane) {
        if (lane.expiry == null) return;
        lane.expiry.cancel(false);
        lane.expiry = null;
        yielding.remove(lane.key);
    }

    // Called with the scheduler lock held. Each queue contains at most
    // eight distinct adjacent cells. Keep the original ticket when another
    // running neighbour prevents a handoff. Never enqueue a worker to wait.
    private boolean park(Lane lane) {
        Lane blocker = neighbour(lane.key,active);
        if (blocker == null) blocker = neighbour(lane.key,reservations);
        if (blocker == null && lane.expiry == null) blocker = neighbour(lane.key,yielding);
        if (blocker == null) return false;
        if (lane.blocker == null) {
            lane.ticket = ++conflicts;
            lane.waitingSince = System.nanoTime();
            lane.redirects = 0;
            parked++;
        } else if (blocker.busy && lane.expiry == null && ++lane.redirects >= 2
                && System.nanoTime()-lane.waitingSince >= PERIOD && neighbour(lane.key,yielding) == null) {
            beginYield(lane);
        }
        lane.blocker = blocker;
        if (blocker.followers == null) blocker.followers = new ArrayList<>(4);
        var waiters = blocker.followers;
        int at = waiters.size();
        while (at > 0 && waiters.get(at-1).ticket > lane.ticket) at--;
        waiters.add(at,lane);
        return true;
    }

    private void handoff(Lane former) {
        var waiters = former.followers;
        if (waiters == null || waiters.isEmpty()) return;
        for (var lane : waiters) {
            if (park(lane)) continue;
            // The reservation now protects this turn. Keep the followers
            // attached until this cell finishes or gives up the reservation.
            endYield(lane);
            lane.blocker = null;
            parked--;
            // Reserve before scheduling. A long step may already be due to
            // run again, but it cannot overtake the neighbour it just freed.
            reservations.add(lane.key);
            handoffs++;
            lane.schedule(0);
        }
        waiters.clear();
    }

    private void pulse(Lane lane) {
        List<Entry> wave;
        Runnable[] members;
        long start, generation;
        synchronized (lock) {
            if (closed || !enabled || lanes.get(lane.key) != lane) return;
            lane.wakeup = null;
            if (lane.waiting.isEmpty() && lane.members.isEmpty()) { retire(lane); return; }
            if (!reservations.remove(lane.key) && park(lane)) return;
            lane.busy = true;
            active.add(lane.key);
            peak = Math.max(peak, active.size());
            start = System.nanoTime();
            generation = stopGeneration;
            members = lane.snapshot();
            int count = Math.min(MAX_SLICE, lane.waiting.size());
            wave = count == 0 ? List.of() : new ArrayList<>(count);
            for (int i = 0; i < count; i++) wave.add(lane.waiting.removeFirst());
        }
        for (var member : members) member.run();
        int ran = 0;
        for (Entry entry : wave) {
            if (!entry.handle.open()) continue;
            if (stopGeneration != generation) break;
            try {
                ran++;
                entry.work.compute();
                entry.remaining--;
            } catch (Throwable ex) { entry.failure = ex; }
        }
        synchronized (lock) {
            long end = System.nanoTime();
            lane.busy = false;
            active.remove(lane.key);
            handoff(lane);
            lane.cost = end - start;
            lane.worst = Math.max(lane.worst, lane.cost);
            longest = Math.max(longest, lane.cost);
            lane.ticks++;
            pulses++;
            steps += ran;
            for (Entry entry : wave) {
                if (!live.contains(entry)) continue;
                if (!entry.handle.open() || entry.failure != null || entry.remaining == 0) completed.addLast(entry);
                else lane.waiting.addLast(entry);
            }
            if (closed || !enabled) { retire(lane); return; }
            if (members.length != 0 && lane.members.isEmpty() && lane.waiting.isEmpty()) {
                // A resident moved or detached while in flight. An arbitrary
                // number of stale empty cells must not live until the next tick.
                retire(lane);
                return;
            }
            // One extra wakeup lets new entries reuse the cell's deadline.
            // Long steps never cause a burst of catch-up ticks.
            // Keep the previous deadline through normal executor jitter instead
            // of adding that jitter to every 50 ms period. Reset after a stall.
            long target = lane.next;
            if (target == 0 || start - target > 5_000_000L) target = start;
            lane.next = target + PERIOD;
            lane.schedule(lane.next - end);
        }
    }

    private void retire(Lane lane) {
        lanes.remove(lane.key, lane);
        if (lane.blocker != null) {
            lane.blocker.followers.remove(lane);
            lane.blocker = null;
            parked--;
        }
        endYield(lane);
        reservations.remove(lane.key);
        handoff(lane);
        history.put(lane.key, lane.view());
        if (history.size() > 32) history.remove(history.keySet().iterator().next());
    }

    private void finish(Entry entry) {
        synchronized (lock) { if (!live.remove(entry)) return; }
        Outcome outcome;
        Throwable failure = null;
        try {
            if (!entry.handle.claim()) outcome = Outcome.CANCELLED;
            else if (entry.failure != null) { outcome = null; failure = entry.failure; }
            else if (!entry.loaded) outcome = Outcome.UNLOADED;
            else outcome = entry.work.commit() ? Outcome.COMMITTED : Outcome.STALE;
        } catch (RuntimeException | AssertionError | LinkageError ex) { outcome = null; failure = ex; }
        catch (Error fatal) {
            synchronized (lock) { failed++; }
            entry.handle.future.completeExceptionally(fatal);
            throw fatal;
        }
        synchronized (lock) {
            if (failure != null) failed++;
            else if (outcome == Outcome.COMMITTED) committed++;
            else skipped++;
        }
        if (failure != null) entry.handle.future.completeExceptionally(failure);
        else entry.handle.future.complete(outcome);
    }

    /** Invalidate even in-flight computations without joining them or allowing a late commit. */
    public void setEnabled(boolean value) {
        checkOwner();
        List<Entry> rest;
        synchronized (lock) {
            if (closed && value) return;
            enabled = value;
            if (enabled) return;
            stopGeneration++;
            parked = 0;
            reservations.clear();
            for (var lane : lanes.values()) {
                endYield(lane);
                lane.blocker = null;
                if (lane.followers != null) lane.followers.clear();
            }
            for (var resident : List.copyOf(residents)) resident.detach(null);
            rest = new ArrayList<>(live);
            live.clear();
            incoming.clear();
            completed.clear();
            for (var it = lanes.values().iterator(); it.hasNext();) {
                var lane = it.next();
                lane.waiting.clear();
                if (!lane.busy) {
                    if (lane.wakeup != null) lane.wakeup.cancel(false);
                    it.remove();
                }
            }
            skipped += rest.size();
        }
        for (Entry entry : rest) entry.handle.reject(Outcome.STOPPED);
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Not the regional clock owner");
    }
    public Stats stats() {
        synchronized (lock) {
            return new Stats(pulses, steps, committed, skipped, failed, rejected, live.size(), completed.size(),
                    lanes.size(), active.size(), peak, conflicts, longest);
        }
    }
    public List<View<D>> views(int limit) {
        if (limit < 1 || limit > 256) throw new IllegalArgumentException("Invalid view limit");
        synchronized (lock) {
            List<View<D>> views = new ArrayList<>(limit);
            for (Lane lane : lanes.values()) {
                if (views.size() == limit) break;
                views.add(lane.view());
            }
            if (views.size() < limit) {
                var recent = new ArrayList<>(history.values());
                Collections.reverse(recent);
                for (var view : recent) {
                    if (views.size() == limit) break;
                    if (!lanes.containsKey(view.key())) views.add(view);
                }
            }
            return List.copyOf(views);
        }
    }
    public String status() {
        Stats s;
        int sleeping, turns, windows;
        long woken, opened, expired;
        synchronized (lock) {
            s = stats();
            sleeping = parked;
            turns = reservations.size();
            woken = handoffs;
            windows = yielding.size();
            opened = yieldWindows;
            expired = yieldExpired;
        }
        return "clockCells=" + s.cells() + " clockBusy=" + s.running() + " clockPeak=" + s.peak()
                + " clockPulses=" + s.pulses() + " clockSteps=" + s.steps() + " clockPending=" + s.pending()
                + " clockCommitted=" + s.committed() + " clockSkipped=" + s.skipped()
                + " clockErrors=" + s.failed() + " clockRejected=" + s.rejected() + " clockConflicts=" + s.conflicts()
                + " clockParked=" + sleeping + " clockTurns=" + turns + " clockHandoffs=" + woken
                + " clockYielding=" + windows + " clockYieldWindows=" + opened + " clockYieldExpired=" + expired;
    }
    public boolean terminated() { return terminated || executor.isTerminated(); }

    @Override public void close() {
        checkOwner();
        synchronized (lock) {
            if (closed) return;
            closed = true;
        }
        setEnabled(false);
        executor.shutdown();
        boolean interrupted = false;
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            interrupted = true;
        } finally {
            terminated = executor.isTerminated();
            if (interrupted) owner.interrupt();
        }
    }
}

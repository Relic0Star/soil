package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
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
    public record View<D>(Key<D> key, long ticks, long workNanos, long longestNanos, int queued,
                          boolean running, boolean draining) {
        public View(Key<D> key, long ticks, long workNanos, long longestNanos, int queued, boolean running) {
            this(key, ticks, workNanos, longestNanos, queued, running, false);
        }
    }
    /** TPS is -1 during the first second and after retirement. MSPT is -1 without completed pulses. */
    public record Timing<D>(View<D> view, boolean live, boolean parked, int samples, long windowNanos,
                            double tps, double mspt, long inFlightNanos, long waitingNanos) {}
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
    private final int capacity, budget, cellSize, workers;
    private final ClockBudget quota;
    private int lastLimit;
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
    // A handle can escape for the lifetime of a mod. Its notification queue
    // contains only phase tokens. Only the scheduler can resolve one to a job.
    private final Map<AtomicInteger, Entry> live = new LinkedHashMap<>();
    private final Set<Resident<?>> residents = new LinkedHashSet<>();
    private long residentTicks, migrations, stale, residentFailures, residentRejected;
    private final ArrayDeque<Entry> incoming = new ArrayDeque<>(), completed = new ArrayDeque<>();
    private final Queue<AtomicInteger> cancellations = new ConcurrentLinkedQueue<>();
    private final LinkedHashMap<Key<D>, Timing<D>> history = new LinkedHashMap<>(32, .75f, true);
    private long pulses, steps, committed, skipped, failed, rejected, conflicts, longest;
    private int peak;
    private boolean enabled, closed, observerProvisioned;
    private boolean draining; // only the owner calls drain()
    private volatile boolean terminated;
    // A stop fences all unstarted entries in one write, before the first
    // completion listener runs. Re-enabling never revives an old wave.
    private volatile long stopGeneration;

    private final class Entry {
        final RegionMailbox.Handle handle = new RegionMailbox.Handle(cancellations);
        final RegionMailbox.Work<D> work;
        Lane waiting;
        Entry previous, next;
        Wave wave;
        int slot;
        int remaining;
        boolean loaded;
        Throwable failure;
        Entry(RegionMailbox.Work<D> work, int count) { this.work = work; remaining = count; }
    }

    // The owner can detach a cancelled slot even while the worker is blocked
    // in another step. Never take the scheduler lock or call user code here.
    private final class Wave {
        final ArrayList<Entry> entries;
        private Entry running;
        private boolean cancelledWhileRunning;
        Wave(int count) { entries = new ArrayList<>(count); }
        synchronized Entry claim(int index) {
            if (cancelledWhileRunning) {
                // The previous step returned. A later step could block again.
                cancellations.add(running.handle.phase);
                cancelledWhileRunning = false;
            }
            return running = entries.get(index);
        }
        synchronized boolean detach(Entry entry) {
            if (running == entry) {
                cancelledWhileRunning = true;
                return false;
            }
            entries.set(entry.slot, null);
            return true;
        }
        synchronized void discard() {
            // A blocked callback may outlive shutdown. It needs only its
            // local reference, never the rest of the stopped batch.
            Collections.fill(entries, null);
            running = null;
            cancelledWhileRunning = false;
        }
    }

    private final class Lane {
        final Key<D> key;
        // Scheduler lock only. Reuse the entry across steps. Removing a
        // cancelled task never traverses the queue or allocates a new node.
        private Entry head, tail;
        private Wave wave;
        private int queued;
        void enqueue(Entry entry) {
            entry.waiting = this;
            entry.previous = tail;
            if (tail == null) head = entry;
            else tail.next = entry;
            tail = entry;
            queued++;
        }
        void unlink(Entry entry) {
            if (entry.previous == null) head = entry.next;
            else entry.previous.next = entry.next;
            if (entry.next == null) tail = entry.previous;
            else entry.next.previous = entry.previous;
            entry.waiting = null;
            entry.previous = entry.next = null;
            queued--;
        }
        private final Set<Binding> members = new LinkedHashSet<>();
        // The scheduler lock guards construction and invalidation. A worker
        // keeps its immutable array until the end of its pulse. Each binding
        // still checks the current generation before invoking user code.
        private Runnable[] roster = NO_MEMBERS;
        void add(Binding binding) { members.add(binding); roster = null; }
        void remove(Binding binding) { members.remove(binding); roster = null; }
        // Under the scheduler lock. A returning step will wake its latest binding.
        long delay() {
            if (head != null) return 0;
            long now = System.nanoTime(), first = Long.MAX_VALUE;
            for (var binding : members) {
                long delay = binding.target.delay(now);
                if (delay == 0) return 0;
                first = Math.min(first, delay);
            }
            return first;
        }
        Runnable[] snapshot() {
            if (roster == null)
                roster = members.isEmpty() ? NO_MEMBERS : members.toArray(new Runnable[members.size()]);
            return roster;
        }
        ScheduledFuture<?> wakeup;
        Object cooling;
        Lane blocker;
        ArrayList<Lane> followers;
        long ticket, waitingSince;
        int redirects;
        long window;
        ScheduledFuture<?> expiry;
        long next, ticks, cost, worst, started, pulseGeneration;
        CellTiming timing;
        boolean busy;
        Lane(Key<D> key) { this.key = key; }
        boolean running() { return busy && pulseGeneration == stopGeneration; }
        boolean live() { return running() || head != null || !members.isEmpty(); }
        Timing<D> timedView(long now, boolean live) {
            var view = new View<>(key, ticks, cost, worst, queued + members.size(),
                    running(), busy && pulseGeneration != stopGeneration);
            return timing.snapshot(view, live, now, view.running() ? now - started : 0,
                    blocker == null ? 0 : now - waitingSince, blocker != null);
        }
        void kick(long delay) {
            // A stopped worker can still hold this cell when a new generation binds.
            if (timing == null) timing = new CellTiming(System.nanoTime());
            if (busy || blocker != null || delay == Long.MAX_VALUE) return;
            if (wakeup != null) {
                // Only a migration deadline can be advanced, never the cell's normal period.
                if (cooling == null || wakeup.getDelay(TimeUnit.NANOSECONDS) <= delay) return;
                wakeup.cancel(false);
                wakeup = null;
                cooling = null;
            }
            if (delay > 0) {
                cooling = new Object();
                schedule(delay);
                return;
            }
            // At saturation a neighbour can finish before a queued pulse ever
            // claims its turn. Register the waiter now, without a worker.
            var running = active.size() == executor.getCorePoolSize() ? neighbour(key, active) : null;
            if (running != null) parkBehind(this, running);
            else schedule(0);
        }
        void schedule(long delay) {
            // cancel(false) can race a callback already waiting to acquire the lock.
            var token = cooling;
            wakeup = executor.schedule(() -> pulse(this, token), Math.max(0L, delay), TimeUnit.NANOSECONDS);
        }
    }

    private Key<D> cell(RegionMailbox.Location<D> pos) {
        return new Key<>(Objects.requireNonNull(pos.dimension()),
                Math.floorDiv(pos.chunkX(), cellSize), Math.floorDiv(pos.chunkZ(), cellSize));
    }

    // A blocked step can outlive its siblings. Let unlink release their state
    // even while a worker still holds the previous roster.
    private final class Binding implements Runnable {
        private volatile Resident<?> target;
        private final long generation;
        Binding(Resident<?> target, long generation) { this.target = target; this.generation = generation; }
        @Override public void run() {
            var resident = target;
            if (resident != null) resident.advance(generation);
        }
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
        private Binding binding;
        private boolean computing, hasRun, transferred;
        private ScheduledFuture<?> cancellationCheck;
        private Runnable observer;
        // Only the owner pauses or binds a resident. A worker may retire it,
        // in which case the volatile publication is always terminal.
        private boolean paused;
        private long lastStart;

        private Resident(Key<D> key, S initial, UnaryOperator<S> step, int limit, BooleanSupplier permitted) {
            this.permitted = permitted;
            this.limit = limit;
            this.step = Objects.requireNonNull(step);
            Objects.requireNonNull(initial);
            // Leave room for cancellation checks before a moving task can enter user code.
            if (permitted != null && !observerProvisioned) {
                growPool();
                observerProvisioned = true;
            }
            growPool();
            bind(key, 1, 0, initial);
        }

        // Everything except reading a publication and performing the pure step
        // is serialized by the scheduler lock. Publishing is the linearization
        // point for both a successful step and a change of ownership.
        private void bind(Key<D> key, long generation, long ticks, S value) {
            paused = false;
            lane = lanes.computeIfAbsent(key, Lane::new);
            binding = new Binding(this, generation);
            lane.add(binding);
            published = new Snapshot<>(key, generation, ticks, value, true, null);
            // A neighbour can park the destination. Check only the atomic permit, without taking a cell turn.
            if (computing && permitted != null && cancellationCheck == null) watchCancellation();
            lane.kick(delay(System.nanoTime()));
        }

        // Re-arm under the same lock as pool growth. A periodic future can requeue outside it.
        private void watchCancellation() {
            observer = new Runnable() {
                public void run() {
                    synchronized (lock) {
                        if (observer != this) return;
                        if (!permitted.getAsBoolean()) detach(null);
                        else cancellationCheck = executor.schedule(this, PERIOD, TimeUnit.NANOSECONDS);
                    }
                }
            };
            cancellationCheck = executor.schedule(observer, PERIOD, TimeUnit.NANOSECONDS);
        }

        private void stopChecking() {
            if (cancellationCheck == null) return;
            cancellationCheck.cancel(false);
            cancellationCheck = null;
            observer = null;
        }

        private long delay(long now) {
            return computing ? Long.MAX_VALUE : cooldown(now);
        }

        private long cooldown(long now) {
            return transferred && hasRun ? Math.max(0L, PERIOD - (now - lastStart)) : 0;
        }

        private void advance(long generation) {
            Snapshot<D,S> before;
            synchronized (lock) {
                before = published;
                if (!before.attached() || before.generation() != generation || closed || !enabled) return;
                // A slow owner must not let cancelled simulations keep
                // entering user operators on an independent clock.
                if (permitted != null && !permitted.getAsBoolean()) { detach(null); return; }
                if (computing) return;
                long now = System.nanoTime();
                if (cooldown(now) > 0) return;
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
                stopChecking();
                // A move fences the result, but cancellation belongs to the whole resident.
                boolean outdated = published != before || closed || !enabled;
                if (outdated) stale++;
                if (permitted != null && !permitted.getAsBoolean()) { detach(null); return; }
                if (outdated) {
                    // A move can be followed by further moves, a pause or a stop while computing.
                    if (lane != null && enabled && !closed) lane.kick(delay(System.nanoTime()));
                    return;
                }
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
            binding.target = null;
            lane.remove(binding);
            if (!lane.busy && lane.members.isEmpty() && lane.head == null) {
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
                stopChecking();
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
            stopChecking();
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
        this.workers = workers;
        this.cellSize = cellSize;
        this.capacity = capacity;
        this.budget = budget;
        quota = new ClockBudget(budget);
        lastLimit = budget;
        threads = WorkerThreads.forClock("RegionForge-Clock", group);
        executor = new ScheduledThreadPoolExecutor(0, threads);
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        enabled = true;
    }

    // ScheduledThreadPoolExecutor enqueues before starting a worker. Grow under the scheduler
    // lock, before publishing work, so a failed start cannot leave an executable copy.
    private void growPool() {
        int size = executor.getCorePoolSize();
        if (size == workers) return;
        try {
            executor.setCorePoolSize(size + 1);
            if (!executor.prestartCoreThread() && executor.getPoolSize() <= size)
                throw new RejectedExecutionException("Clock worker did not start");
        } catch (Throwable failure) {
            executor.setCorePoolSize(size);
            throw failure;
        }
    }

    public RegionTask submit(RegionMailbox.Work<D> work, int count) {
        if (count < 1 || count > MAX_STEPS) throw new IllegalArgumentException("Invalid number of regional steps");
        var entry = new Entry(Objects.requireNonNull(work), count);
        Outcome reason;
        synchronized (lock) {
            if (!enabled || closed) reason = Outcome.STOPPED;
            else if (live.size() >= capacity) reason = Outcome.OVERLOADED;
            else {
                live.put(entry.handle.phase, entry);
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
        drain(budget, 0);
    }

    /** Owner tick path. Under pressure keep both cohorts progressing. */
    public void drainAdaptive(boolean underPressure) {
        // A busy world still needs cheap cancellations and machine frames
        // to flow. Tighten both ceilings without serializing the entire queue.
        int limit = quota.current();
        if (underPressure) limit = Math.min(limit, Math.max(1, budget / 4));
        drain(limit, underPressure ? ClockBudget.TARGET_NANOS / 4 : ClockBudget.TARGET_NANOS);
    }

    private void drain(int limit, long target) {
        checkOwner();
        if (draining) return;
        draining = true;
        try { drainOnce(limit, target); }
        finally { draining = false; }
    }

    private void drainOnce(int limit, long target) {
        boolean adapt = target > 0;
        List<Entry> finish, start;
        long generation, begin;
        synchronized (lock) {
            if (!enabled || closed) return;
            if (incoming.isEmpty() && completed.isEmpty() && cancellations.isEmpty()) return;
            lastLimit = limit;
            begin = adapt ? System.nanoTime() : 0;
            retireCancelled(Math.max(4, limit));
            if (incoming.isEmpty() && completed.isEmpty()) return;
            generation = stopGeneration;
            finish = completed.isEmpty() ? List.of() : new ArrayList<>(Math.min(limit, completed.size()));
            start = incoming.isEmpty() ? List.of() : new ArrayList<>(Math.min(limit, incoming.size()));
            for (int i = 0; i < limit && !completed.isEmpty(); i++) finish.add(completed.removeFirst());
            for (int i = 0; i < limit && !incoming.isEmpty(); i++) start.add(incoming.removeFirst());
        }
        int delivered = 0, started = 0;
        boolean expired = false;
        try {
            while (delivered < finish.size() && generation == stopGeneration) {
                finish(finish.get(delivered++));
                if (adapt && System.nanoTime() - begin >= target) {
                    expired = true;
                    break;
                }
            }
            // Only the owner can invalidate an admitted entry. Cancellation
            // changes its token but keeps its slot until a terminal result.
            while (started < start.size() && generation == stopGeneration) {
                // Admit at least one even after a slow delivery. Never let
                // an inline completion jump ahead of the deferred suffix.
                boolean inline = !expired && delivered < limit;
                if (capture(start.get(started++), generation, inline)) delivered++;
                if (adapt && System.nanoTime() - begin >= target) break;
            }
            if (adapt && generation == stopGeneration)
                quota.observe(System.nanoTime() - begin, started, delivered, target);
        } finally {
            // On expiry or failure only untouched work returns to the front.
            // A callback that threw must never run a second time.
            if (delivered < finish.size() || started < start.size()) synchronized (lock) {
                if (generation == stopGeneration) {
                    for (int i = finish.size()-1; i >= delivered; i--) completed.addFirst(finish.get(i));
                    for (int i = start.size()-1; i >= started; i--) incoming.addFirst(start.get(i));
                }
            }
        }
    }

    // Cancellation never scans unrelated cells. Stale, incoming and already
    // completed tokens need no work. Notification remains owner-budgeted.
    private void retireCancelled(int limit) {
        // One extra notification is possible when a running step returns.
        // Pay down stale tokens without doubling the number of lane removals.
        for (long scans = 2L * limit; scans > 0 && limit > 0; scans--) {
            var token = cancellations.poll();
            if (token == null) return;
            Entry entry = live.get(token);
            if (entry == null) continue;
            Lane lane = entry.waiting;
            if (lane != null) {
                lane.unlink(entry);
                if (!lane.busy && lane.head == null && lane.members.isEmpty()) {
                    if (lane.wakeup != null) lane.wakeup.cancel(false);
                    retire(lane);
                }
            } else {
                if (entry.wave == null || !entry.wave.detach(entry)) continue;
                entry.wave = null;
            }
            completed.addLast(entry);
            limit--;
        }
    }

    /** True only when intake consumed a completion slot in this owner pass. */
    private boolean capture(Entry entry, long generation, boolean canDeliver) {
        Key<D> key = null;
        try {
            if (entry.handle.open()) {
                try {
                    var target = entry.work.capture();
                    if (target != null && entry.handle.open()) key = cell(target);
                } catch (Throwable ex) { RegionMailbox.rethrowFatal(ex); entry.failure = ex; }
            }
            if (generation != stopGeneration) return false;
            if (key == null) {
                // Cancelled, unloaded and failed captures also run completion listeners.
                if (canDeliver) { finish(entry); return true; }
                synchronized (lock) { completed.addLast(entry); }
                return false;
            }
            entry.loaded = true;
            synchronized (lock) {
                growPool();
                Lane lane = lanes.computeIfAbsent(key, Lane::new);
                lane.enqueue(entry);
                try { lane.kick(0); }
                catch (Throwable problem) {
                    lane.unlink(entry);
                    throw problem;
                }
            }
            return false;
        } catch (Throwable fatal) {
            boolean removed;
            synchronized (lock) {
                removed = live.remove(entry.handle.phase) != null;
                if (removed) failed++;
            }
            if (removed) {
                if (entry.handle.claim()) entry.handle.future.completeExceptionally(fatal);
                else entry.handle.future.complete(Outcome.CANCELLED);
            }
            throw fatal;
        }
    }

    private static boolean adjacent(Key<?> a, Key<?> b) {
        return Math.abs((long)a.x()-b.x()) <= 1 && Math.abs((long)a.z()-b.z()) <= 1;
    }

    private Lane neighbour(Key<D> key, Set<Key<D>> occupied) {
        if (occupied.isEmpty()) return null;
        for (var other : occupied) {
            if (Objects.equals(key.dimension(), other.dimension()) && adjacent(key, other)) return lanes.get(other);
        }
        return null;
    }

    // A-X-B: A and B can overlap each other indefinitely. After X has
    // waited a period AND changed competing blockers twice, let the active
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
                // The same waiter needs one more real handoff. A timeout alone never renews its window.
                lane.redirects = 1;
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
        parkBehind(lane, blocker);
        return true;
    }

    private void parkBehind(Lane lane, Lane blocker) {
        if (lane.blocker == null) {
            lane.ticket = ++conflicts;
            lane.waitingSince = System.nanoTime();
            lane.redirects = 0;
            parked++;
        // At saturation the opposite side may already own a turn without a worker.
        // A FIFO transfer between mutually exclusive neighbours needs no courtesy window.
        } else if (lane.expiry == null && (blocker.busy || (reservations.contains(blocker.key)
                && !adjacent(lane.blocker.key, blocker.key))) && ++lane.redirects >= 2
                && System.nanoTime()-lane.waitingSince >= PERIOD && neighbour(lane.key,yielding) == null
                && lane.delay() == 0) {
            beginYield(lane);
        }
        lane.blocker = blocker;
        if (blocker.followers == null) blocker.followers = new ArrayList<>(4);
        var waiters = blocker.followers;
        int at = waiters.size();
        while (at > 0 && waiters.get(at-1).ticket > lane.ticket) at--;
        waiters.add(at,lane);
    }

    private Lane handoff(Lane former) {
        var waiters = former.followers;
        if (waiters == null || waiters.isEmpty()) return null;
        Lane granted = null;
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
            granted = lane;
        }
        waiters.clear();
        return granted;
    }

    private void pulse(Lane lane, Object token) {
        Wave wave;
        Runnable[] members;
        long start, generation;
        synchronized (lock) {
            if (closed || !enabled || lanes.get(lane.key) != lane || lane.cooling != token) return;
            lane.cooling = null;
            lane.wakeup = null;
            if (lane.head == null && lane.members.isEmpty()) { retire(lane); return; }
            boolean reserved = reservations.remove(lane.key);
            long remaining = lane.delay();
            if (remaining != 0) {
                // Its last ready job may have been cancelled while this turn was parked.
                if (reserved) handoff(lane);
                lane.kick(remaining);
                return;
            }
            if (!reserved && park(lane)) return;
            lane.busy = true;
            active.add(lane.key);
            peak = Math.max(peak, active.size());
            lane.started = start = System.nanoTime();
            lane.pulseGeneration = generation = stopGeneration;
            members = lane.snapshot();
            int count = Math.min(MAX_SLICE, lane.queued);
            wave = count == 0 ? null : new Wave(count);
            lane.wave = wave;
            if (wave != null) {
                for (int i = 0; i < count; i++) {
                    var entry = lane.head;
                    lane.unlink(entry);
                    entry.wave = wave;
                    entry.slot = i;
                    wave.entries.add(entry);
                }
            }
        }
        for (var member : members) member.run();
        int ran = 0;
        for (int i = 0; wave != null && i < wave.entries.size(); i++) {
            Entry entry = wave.claim(i);
            if (entry == null || !entry.handle.open()) continue;
            if (stopGeneration != generation) break;
            try {
                ran++;
                entry.work.compute();
                entry.remaining--;
            } catch (Throwable ex) { entry.failure = ex; }
        }
        synchronized (lock) {
            long end = System.nanoTime();
            lane.wave = null;
            lane.busy = false;
            active.remove(lane.key);
            var granted = handoff(lane);
            if (generation == stopGeneration) {
                lane.cost = end - start;
                lane.worst = Math.max(lane.worst, lane.cost);
                lane.ticks++;
                lane.timing.complete(end, lane.cost);
            }
            longest = Math.max(longest, end - start);
            pulses++;
            steps += ran;
            if (wave != null) for (Entry entry : wave.entries) {
                if (entry == null || !live.containsKey(entry.handle.phase)) continue;
                entry.wave = null;
                if (!entry.handle.open() || entry.failure != null || entry.remaining == 0) completed.addLast(entry);
                else lane.enqueue(entry);
            }
            if (closed || !enabled) { retire(lane); return; }
            if (generation != stopGeneration) {
                // The old pulse only releases ownership. A new binding is due now,
                // so take its place behind the granted neighbour before a later arrival.
                lane.next = 0;
                long remaining = lane.delay();
                if (!lane.live()) retire(lane);
                else if (granted != null && remaining == 0) parkBehind(lane, granted);
                else lane.kick(remaining);
                return;
            }
            if (members.length != 0 && lane.members.isEmpty() && lane.head == null) {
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
            // Handoff and requeueing may themselves have crossed the next deadline.
            long delay = lane.next - System.nanoTime();
            // A granted neighbour already owns the next turn. Don't wake a worker just to park.
            if (granted != null && delay <= 0 && lane.delay() == 0)
                parkBehind(lane, granted);
            else lane.schedule(delay);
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
        if (lane.timing == null) return;
        history.put(lane.key, lane.timedView(System.nanoTime(), false));
        if (history.size() > 32) history.remove(history.keySet().iterator().next());
    }

    private void finish(Entry entry) {
        synchronized (lock) { if (live.remove(entry.handle.phase) == null) return; }
        Outcome outcome;
        Throwable failure = null;
        try {
            if (!entry.handle.claim()) outcome = Outcome.CANCELLED;
            else if (entry.failure != null) { outcome = null; failure = entry.failure; }
            else if (!entry.loaded) outcome = Outcome.UNLOADED;
            else outcome = entry.work.commit() ? Outcome.COMMITTED : Outcome.STALE;
        } catch (Throwable ex) {
            synchronized (lock) { failed++; }
            entry.handle.future.completeExceptionally(ex);
            RegionMailbox.rethrowFatal(ex);
            return;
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
            history.clear();
            quota.reset();
            lastLimit = budget;
            parked = 0;
            reservations.clear();
            for (var lane : lanes.values()) {
                lane.timing = null;
                lane.ticks = lane.cost = lane.worst = 0;
                endYield(lane);
                if (lane.wave != null) lane.wave.discard();
                lane.blocker = null;
                if (lane.followers != null) lane.followers.clear();
            }
            for (var resident : List.copyOf(residents)) resident.detach(null);
            rest = new ArrayList<>(live.values());
            live.clear();
            cancellations.clear();
            incoming.clear();
            completed.clear();
            for (var it = lanes.values().iterator(); it.hasNext();) {
                var lane = it.next();
                lane.head = lane.tail = null;
                lane.queued = 0;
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
        return timings(limit).stream().map(Timing::view).toList();
    }
    /** Live cells first, then recently retired cells with their final sample window frozen. */
    public List<Timing<D>> timings(int limit) {
        if (limit < 1 || limit > 256) throw new IllegalArgumentException("Invalid view limit");
        synchronized (lock) {
            long now = System.nanoTime();
            var views = new ArrayList<Timing<D>>(limit);
            var idle = new ArrayList<Lane>();
            for (Lane lane : lanes.values()) {
                if (views.size() == limit) break;
                if (lane.timing == null) continue;
                if (lane.live()) views.add(lane.timedView(now, true));
                else if (idle.size() < limit) idle.add(lane);
            }
            // A drained one-shot lane can still be waiting for its final wakeup.
            for (var lane : idle) {
                if (views.size() == limit) break;
                views.add(lane.timedView(now, false));
            }
            if (views.size() < limit) {
                var recent = new ArrayList<>(history.values());
                Collections.reverse(recent);
                for (var view : recent) {
                    if (views.size() == limit) break;
                    if (!lanes.containsKey(view.view().key())) views.add(view);
                }
            }
            return List.copyOf(views);
        }
    }
    public String status() {
        Stats s;
        int sleeping, turns, windows, usedLimit, oldPulses = 0;
        long woken, opened, expired;
        synchronized (lock) {
            s = stats();
            for (var key : active) if (!lanes.get(key).running()) oldPulses++;
            sleeping = parked;
            turns = reservations.size();
            woken = handoffs;
            windows = yielding.size();
            opened = yieldWindows;
            expired = yieldExpired;
            usedLimit = lastLimit;
        }
        return "clockCells=" + s.cells() + " clockBusy=" + s.running() + " clockPeak=" + s.peak()
                + " clockDraining=" + oldPulses
                + " clockQuota=" + quota.current() + " clockLastLimit=" + usedLimit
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

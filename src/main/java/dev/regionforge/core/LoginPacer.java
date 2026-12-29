package dev.regionforge.core;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * Optional extra task in a Forge negotiation. The network side only enqueues.
 * The server thread owns tick(), close() and the release counters. It completes
 * futures after dropping the lock so callbacks cannot stall the producer.
 * Forge still waits for all other handlers and performs its usual login checks.
 */
public final class LoginPacer implements AutoCloseable {
    private record Waiting(BooleanSupplier connected, CompletableFuture<Void> next) {}
    private final ArrayDeque<Waiting> waiting = new ArrayDeque<>();
    private final int rate;
    private final int capacity;
    private boolean stopped;
    private int peak;
    private long queued, released, departed, overflow, stoppedPending, errors;

    public LoginPacer(int rate) {
        if (rate < 0 || rate > 16) throw new IllegalArgumentException("Expected 0..16 login completions per tick");
        this.rate = rate;
        this.capacity = Math.min(128, 40 * rate);
    }

    /** Null means this connection proceeds without an extra waiting task. */
    public synchronized CompletableFuture<Void> defer(BooleanSupplier connected) {
        Objects.requireNonNull(connected);
        if (rate == 0 || stopped) return null;
        if (waiting.size() >= capacity) {
            // Keep at most forty ticks of extra work. This is load smoothing,
            // not an admission policy. Overflow leaves the normal handshake intact.
            overflow++;
            return null;
        }
        var next = new CompletableFuture<Void>();
        waiting.addLast(new Waiting(connected, next));
        queued++;
        peak = Math.max(peak, waiting.size());
        return next;
    }

    public boolean enabled() { return rate > 0; }

    public void tick() {
        int limit;
        synchronized (this) { limit = waiting.size(); }
        int budget = rate;
        while (budget > 0 && limit-- > 0) {
            Waiting item;
            synchronized (this) { item = waiting.pollFirst(); }
            if (item == null) return;
            try {
                if (!item.next.isDone() && item.connected.getAsBoolean()) {
                    released++;
                    budget--;
                } else departed++;
            } catch (RuntimeException | LinkageError failedProbe) {
                // A failed liveness probe must not wedge the handshake, deny or
                // grant a login, or turn one connection into a failed server tick.
                errors++;
                budget--;
            } finally { item.next.complete(null); }
        }
    }

    @Override public void close() {
        for (;;) {
            Waiting item;
            synchronized (this) {
                stopped = true;
                item = waiting.pollFirst();
            }
            if (item == null) return;
            stoppedPending++;
            item.next.complete(null);
        }
    }

    public record Snapshot(int rate, int capacity, int pending, int peak, long queued, long released,
                           long departed, long overflow, long stopped, long errors) {
        @Override public String toString() {
            return "logins rate=" + rate + " capacity=" + capacity + " pending=" + pending
                    + " peak=" + peak + " queued=" + queued + " released=" + released
                    + " departed=" + departed + " overflow=" + overflow + " stopped=" + stopped + " errors=" + errors;
        }
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(rate, capacity, waiting.size(), peak, queued, released, departed, overflow, stoppedPending, errors);
    }
}

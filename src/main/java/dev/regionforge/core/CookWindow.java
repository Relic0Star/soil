package dev.regionforge.core;

/**
 * The strict interior of a successful vanilla cooking cycle. Only counters
 * are represented. The clock can signal when the next recipe is due, but
 * only the level can complete it or handle fuel exhaustion.
 */
public final class CookWindow {
    private final int initialLit, initialProgress;
    private final int limit, steps;
    private volatile long published;
    private volatile boolean due;
    private volatile boolean abandoned;
    private volatile boolean queued = true;

    public CookWindow(int lit, int progress, int total) {
        if (lit < 2 || progress < 1 || total < 3 || progress >= total - 1)
            throw new IllegalArgumentException("Not inside a burn cycle");
        initialLit = lit;
        initialProgress = progress;
        limit = Math.min(200, Math.min(lit - 1, total - 1 - progress));
        int remaining = total - progress;
        // A fuel boundary, or the end of a 200-step window, stays entirely vanilla.
        steps = remaining <= 200 && lit > remaining ? remaining : limit;
        published = pack(lit, progress);
    }

    public int limit() { return limit; }
    public int steps() { return steps; }
    public boolean recipeDue() { return due && !abandoned; }
    public void abandon() { abandoned = true; queued = false; }
    public boolean abandoned() { return abandoned; }

    /** The scheduler owner claims the frame before any worker can run it. */
    public boolean admit() {
        queued = false;
        return !abandoned;
    }

    /** A real tick arrived first. Keep a placeholder until the queue reaches
     * this frame so that the same furnace cannot enqueue a new one every tick. */
    public boolean bypassQueued() {
        if (!queued) return false;
        abandoned = true;
        return true;
    }

    /** Only the assigned region clock can advance this simulation. */
    public void advance() {
        if (abandoned) return;
        long state = published;
        int progress = progress(state);
        if (progress - initialProgress < limit) {
            published = pack(lit(state) - 1, progress + 1);
        } else if (steps > limit && !due) due = true;
    }

    /**
     * An owner consumes at most one credit per actual block-entity tick.
     * A slow global tick can never cause a burst of inventory transitions.
     */
    public long sample(int consumed) {
        if (consumed < 0 || consumed > limit) throw new IllegalArgumentException("Invalid consumption index");
        long state = published;
        int index = Math.min(consumed + 1, progress(state) - initialProgress);
        return pack(initialLit - index, initialProgress + index);
    }
    public static int lit(long state) { return (int) (state >>> 32); }
    public static int progress(long state) { return (int) state; }
    private static long pack(int lit, int progress) { return ((long) lit << 32) | (progress & 0xffffffffL); }
}

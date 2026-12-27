package dev.regionforge.core;

/**
 * The strict interior of a successful vanilla cooking cycle. Only counters
 * are represented. Neither fuel exhaustion nor a completed recipe can ever
 * be published by this object. The level must handle both transitions.
 */
public final class CookWindow {
    private final int initialLit, initialProgress;
    private final int limit;
    private volatile long published;
    private volatile boolean abandoned;

    public CookWindow(int lit, int progress, int total) {
        if (lit < 2 || progress < 1 || total < 3 || progress >= total - 1)
            throw new IllegalArgumentException("Not inside a burn cycle");
        initialLit = lit;
        initialProgress = progress;
        limit = Math.min(200, Math.min(lit - 1, total - 1 - progress));
        published = pack(lit, progress);
    }

    public int limit() { return limit; }
    public void abandon() { abandoned = true; }
    public boolean abandoned() { return abandoned; }

    /** Only the assigned region clock can advance this simulation. */
    public void advance() {
        long state = published;
        int progress = progress(state);
        if (!abandoned && progress - initialProgress < limit) {
            published = pack(lit(state) - 1, progress + 1);
        }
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

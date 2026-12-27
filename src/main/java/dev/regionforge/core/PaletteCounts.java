package dev.regionforge.core;

/**
 * Single pass over local block state ids. All counts belong to one invocation.
 * Replay first insertions in order so the stock table retains its original
 * resize and collision history. Global or unusual ids must go to the table.
 */
public final class PaletteCounts {
    private static final int CAPACITY = 64;
    private final int[] entries = new int[2 * CAPACITY];
    private int size;
    public static boolean local(int id) { return id >= 0 && id < CAPACITY; }
    public int increment(int id) {
        int old = entries[id]++;
        if (old == 0) entries[CAPACITY + size++] = id;
        return old;
    }
    public int size() { return size; }
    public int key(int i) { return entries[CAPACITY + i]; }
    public int count(int id) { return entries[id]; }
}

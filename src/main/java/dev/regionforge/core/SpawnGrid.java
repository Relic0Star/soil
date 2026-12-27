package dev.regionforge.core;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * Conservative broad phase for the two spawn distance visitors. Each bit
 * denotes a player in the original PlayerMap encounter order. Hash collisions
 * add work, never exclusions. Only the original ChunkMap tests decide a match.
 */
public final class SpawnGrid<P> {
    private static final int WORLD_EDGE = 30_000_000;
    private static final double MARGIN = 128.0 + TrackingFrame.PAD + 1.0;
    private final TrackingFrame.Validity token = new TrackingFrame.Validity();
    private final Object[] rows;
    private final long[] cells = new long[256];
    private final long full;
    private int count;
    private long always;

    public SpawnGrid(int size) {
        if (size < 1 || size > Long.SIZE) throw new IllegalArgumentException("Invalid spawn grid size");
        rows = new Object[size];
        full = -1L >>> (Long.SIZE - size);
    }
    public TrackingFrame.Validity validity() { return token; }
    public int size() { return count; }

    // One cell is eight chunks. Use high bits of a mixed hash so regularly
    // spaced camps need not share a bucket.
    private static int bucket(int x, int z) {
        return (x * 0x9e3779b9 ^ z * 0x85ebca6b) >>> 24;
    }
    public void add(P player, double x, double z) {
        if (count == rows.length) throw new IllegalStateException("Full spawn grid");
        long bit = 1L << count;
        rows[count] = Objects.requireNonNull(player);
        count++;
        if (!(Math.abs(x) <= WORLD_EDGE && Math.abs(z) <= WORLD_EDGE)) {
            always |= bit;
            return;
        }
        int minX = (int)Math.floor(x - MARGIN) >> 7, maxX = (int)Math.floor(x + MARGIN) >> 7;
        int minZ = (int)Math.floor(z - MARGIN) >> 7, maxZ = (int)Math.floor(z + MARGIN) >> 7;
        for (int tx = minX; tx <= maxX; tx++)
            for (int tz = minZ; tz <= maxZ; tz++) cells[bucket(tx,tz)] |= bit;
    }
    public Cursor select(int chunkX, int chunkZ) {
        if (count != rows.length) throw new IllegalStateException("Partial spawn grid");
        int edge = WORLD_EDGE >> 4;
        long mask = chunkX < -edge || chunkX >= edge || chunkZ < -edge || chunkZ >= edge || !token.valid()
                ? full : always | cells[bucket(chunkX >> 3, chunkZ >> 3)];
        return new Cursor(mask);
    }

    public final class Cursor implements Iterator<P> {
        private long remaining, suffix = full;
        private Cursor(long mask) { remaining = mask; }
        public int candidates() { return Long.bitCount(remaining); }
        @Override public boolean hasNext() {
            if (!token.valid()) remaining = suffix;
            return remaining != 0;
        }
        @Override @SuppressWarnings("unchecked") public P next() {
            if (!hasNext()) throw new NoSuchElementException();
            int index = Long.numberOfTrailingZeros(remaining);
            remaining &= remaining - 1;
            // Do not shift by index+1: 64 wraps to zero in a Java long shift.
            suffix = full & ((-1L << index) << 1);
            return (P)rows[index];
        }
    }
}

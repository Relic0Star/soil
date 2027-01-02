package dev.regionforge.core;

import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * Immutable order and padded coordinates for one entity tracking map.
 * Each column is a conservative candidate filter. Viewer bits are set
 * before every pairing and never cleared within a frame. Hash collisions
 * only cause extra vanilla checks. An invalidated frame visits its entire
 * remaining suffix in the original iteration order.
 */
public final class TrackingFrame {
    public static final double PAD = 8.0;

    /** Entities retain this tiny token, never the frame or other entities. */
    public static final class Validity {
        private volatile boolean valid = true;
        public boolean valid() { return valid; }
        public void invalidate() { valid = false; }
        public void moved(double originX, double originZ, double x, double z) {
            if (!(Math.abs(x-originX) <= PAD && Math.abs(z-originZ) <= PAD)) invalidate();
        }
    }

    private final Object[] rows;
    private final double[] x, z;
    private final long[] seen;
    private int count;
    private final Validity token = new Validity();

    public TrackingFrame(int size) {
        if (size < 1) throw new IllegalArgumentException("Invalid frame size");
        rows = new Object[size];
        x = new double[size];
        z = new double[size];
        seen = new long[size];
    }
    public Validity validity() { return token; }
    public int size() { return count; }
    public enum Update { CHECK, REMOVE, ABSENT }

    /** Only distance beyond the view limit can exclude a whole passenger stack. */
    public static Update update(double dx, double dz, double limit, long history, Object connection) {
        double distance = dx * dx + dz * dz;
        if (connection == null || !(limit > 0.0) || !Double.isFinite(distance)
                || distance <= limit * limit) return Update.CHECK;
        // A stale bit or a hash collision can only request an extra removal check.
        return history == -1L || mightSee(history, connection) ? Update.REMOVE : Update.ABSENT;
    }
    public static long mask(Object observer) {
        int hash = System.identityHashCode(Objects.requireNonNull(observer));
        return (1L << hash) | (1L << (hash >>> 6));
    }
    public static boolean mightSee(long history, Object observer) {
        long mask = mask(observer);
        return (history & mask) == mask;
    }
    public int append(Object row, double px, double pz, boolean always, long watchers) {
        int i = count++;
        rows[i] = Objects.requireNonNull(row);
        x[i] = px;
        z[i] = pz;
        seen[i] = always || !Double.isFinite(px) || !Double.isFinite(pz) ? -1L : watchers;
        return i;
    }
    public void pair(int slot, Object row, Object viewer) {
        if (slot < 0 || slot >= count || rows[slot] != row) token.invalidate();
        else seen[slot] |= mask(viewer);
    }
    public Cursor select(double px, double pz, double radius, Object viewer) {
        if (count != rows.length) throw new IllegalStateException("Partial tracking frame");
        if (!(radius > 0 && Double.isFinite(radius) && Double.isFinite(px) && Double.isFinite(pz)))
            radius = Double.POSITIVE_INFINITY;
        return new Cursor(px,pz,Math.nextUp(radius+PAD),mask(viewer));
    }
    public final class Cursor {
        private final double px, pz, limit;
        private final long mask;
        private int next, skipped;
        // A selected row stays eligible. Pairing only adds viewer bits,
        // and invalidation can only widen the remaining suffix. Consume
        // this row once without repeating the range and viewer checks.
        private boolean ready;
        private Cursor(double px, double pz, double limit, long mask) {
            this.px=px; this.pz=pz; this.limit=limit; this.mask=mask;
        }
        public boolean hasNext() {
            if (ready) return true;
            if (token.valid()) {
                while (next < count && (seen[next]&mask)!=mask
                        && (Math.abs(x[next]-px)>limit || Math.abs(z[next]-pz)>limit)) {
                    skipped++;
                    next++;
                }
            }
            ready = next < count;
            return ready;
        }
        public Object next() {
            if (!ready && !hasNext()) throw new NoSuchElementException();
            ready = false;
            return rows[next++];
        }
        public int skipped() { return skipped; }
    }
}

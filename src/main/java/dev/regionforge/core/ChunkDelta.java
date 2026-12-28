package dev.regionforge.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable offsets for one ChunkMap. Lazy construction is owner-only.
 * Never retain a player, connection, packet, chunk or level here. */
public final class ChunkDelta {
    public record Offset(int x, int z, boolean entering) {}
    public record Shift(List<Offset> visits, int skipped) {}
    private final int view;
    private final LandingOrder.Visible visible;
    private final Shift[] shifts = new Shift[9];

    public ChunkDelta(int view, LandingOrder.Visible visible) {
        if (view < 2 || view > 34) throw new IllegalArgumentException("watch radius");
        this.view = view;
        this.visible = Objects.requireNonNull(visible);
        int side = 2 * (view + 1) + 1;
        shifts[4] = new Shift(List.of(), side*side);
    }
    public int view() { return view; }

    public Shift shift(int dx, int dz) {
        if (dx < -1 || dx > 1 || dz < -1 || dz > 1) return null;
        int index = (dx+1) * 3 + dz + 1;
        var prior = shifts[index];
        if (prior != null) return prior;
        int r = view + 1, skipped = 0;
        var visits = new ArrayList<Offset>();
        // Same x-major order as ChunkMap.move. Retain every update where
        // the game's own membership predicate changes, in either direction.
        for (int x = Math.min(0,dx)-r; x <= Math.max(0,dx)+r; x++) {
            for (int z = Math.min(0,dz)-r; z <= Math.max(0,dz)+r; z++) {
                boolean before = visible.contains(x,z), after = visible.contains(x-dx,z-dz);
                if (before == after) skipped++;
                else visits.add(new Offset(x,z,after));
            }
        }
        return shifts[index] = new Shift(List.copyOf(visits), skipped);
    }
}

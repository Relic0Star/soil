package dev.regionforge.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure relative offsets. A view belongs to one level, has no player/chunk
 * references, and is rebuilt when the actual watch distance changes.
 */
public final class LandingOrder {
    public record Offset(int x, int z) {
        int ring() { return Math.max(Math.abs(x),Math.abs(z)); }
        int distance() { return x*x + z*z; }
    }
    @FunctionalInterface public interface Visible { boolean contains(int dx, int dz); }
    private final int view;
    private final List<Offset> visits;

    public LandingOrder(int view, Visible predicate) {
        if (view<2 || view>34) throw new IllegalArgumentException("watch radius");
        this.view=view;
        int r=view+1;
        var offsets=new ArrayList<Offset>();
        for(int x=-r;x<=r;x++) for(int z=-r;z<=r;z++) {
            if(predicate.contains(x,z)) offsets.add(new Offset(x,z));
        }
        // A stable order within a ring keeps coordinate ties reproducible.
        offsets.sort(Comparator.comparingInt(Offset::ring).thenComparingInt(Offset::distance));
        visits=List.copyOf(offsets);
    }
    public int view(){ return view; }
    public List<Offset> visits(){ return visits; }
}

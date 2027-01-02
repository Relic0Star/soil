package dev.regionforge.core;

/** Conservative limit for the stock 1.20.1 player-target goals only. */
public final class GoalRange {
    private GoalRange() {}

    public static double edge(double range) {
        // A nonpositive range means "no range check". Vanilla's invisible
        // player allowance is at least two blocks. Only reject outside a
        // padded cube; the original spherical/visibility test decides ties.
        return range > 0 && Double.isFinite(range) ? Math.nextUp(Math.max(range,2.0)) : Double.POSITIVE_INFINITY;
    }

    public static boolean outside(double edge, double dx, double dy, double dz) {
        return outsideAxis(edge,dx) || outsideAxis(edge,dz) || outsideAxis(edge,dy);
    }

    public static boolean outsideAxis(double edge, double delta) {
        return Math.abs(delta)>edge;
    }
}

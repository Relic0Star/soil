package dev.regionforge.core;

/** Interior of the game's padded collision cursor, inclusive on all axes.
 * The caller must still prove that no block in the exterior layer can reach
 * inside this box. Its exterior fits at most two chunks along each axis. */
public record SupportBox(int x0, int y0, int z0, int x1, int y1, int z1) {
    private static final double EPSILON = 1.0e-7;

    public static SupportBox of(double ax, double ay, double az, double bx, double by, double bz) {
        return of(ax,ay,az,bx,by,bz,false);
    }

    public static SupportBox of(double ax,double ay,double az,double bx,double by,double bz,boolean borders) {
        return range(ax,ay,az,bx,by,bz,2e-6,borders);
    }

    public static SupportBox movement(double ax,double ay,double az,double bx,double by,double bz) {
        return movement(ax,ay,az,bx,by,bz,false);
    }

    public static SupportBox movement(double ax,double ay,double az,double bx,double by,double bz,boolean borders) {
        return range(ax,ay,az,bx,by,bz,4.0,borders);
    }

    public int lowX()  { return (x0-1)>>4; }
    public int highX() { return (x1+1)>>4; }
    public int lowZ()  { return (z0-1)>>4; }
    public int highZ() { return (z1+1)>>4; }
    public boolean border() { return lowX()!=highX() || lowZ()!=highZ(); }
    /** The exterior can cross a boundary even when all inspected blocks
     * are in one chunk. Validate every neighbour, but keep a single cursor. */
    public boolean crossesInterior() { return (x0>>4)!=(x1>>4) || (z0>>4)!=(z1>>4); }
    /** Only called for cells inside this padded cursor. */
    public int slot(int x,int z) { return ((x>>4)-lowX()) + 2*((z>>4)-lowZ()); }

    private static SupportBox range(double ax,double ay,double az,double bx,double by,double bz,
                                    double height,boolean borders) {
        if (!(ax >= -30_000_000 && bx <= 30_000_000 && ax <= bx &&
              az >= -30_000_000 && bz <= 30_000_000 && az <= bz &&
              ay >= -2048 && by <= 2048 && ay <= by && by - ay <= height)) return null;
        int x0 = (int)Math.floor(ax - EPSILON), x1 = (int)Math.floor(bx + EPSILON);
        int z0 = (int)Math.floor(az - EPSILON), z1 = (int)Math.floor(bz + EPSILON);
        if (x1-x0 > 2 || z1-z0 > 2) return null;
        var box = new SupportBox(x0, (int)Math.floor(ay - EPSILON), z0, x1, (int)Math.floor(by + EPSILON), z1);
        return borders || !box.border() ? box : null;
    }
}

package dev.regionforge.core;

/** Interior of the game's padded collision cursor, inclusive on all axes.
 * The caller must still prove that no block in the exterior layer can reach
 * inside this box. Restrict both the interior and the exterior to one chunk. */
public record SupportBox(int x0, int y0, int z0, int x1, int y1, int z1) {
    private static final double EPSILON = 1.0e-7;

    public static SupportBox of(double ax, double ay, double az, double bx, double by, double bz) {
        return range(ax,ay,az,bx,by,bz,2e-6);
    }

    public static SupportBox movement(double ax,double ay,double az,double bx,double by,double bz) {
        return range(ax,ay,az,bx,by,bz,4.0);
    }

    private static SupportBox range(double ax,double ay,double az,double bx,double by,double bz,double height) {
        if (!(ax >= -30_000_000 && bx <= 30_000_000 && ax <= bx &&
              az >= -30_000_000 && bz <= 30_000_000 && az <= bz &&
              ay >= -2048 && by <= 2048 && ay <= by && by - ay <= height)) return null;
        int x0 = (int)Math.floor(ax - EPSILON), x1 = (int)Math.floor(bx + EPSILON);
        int z0 = (int)Math.floor(az - EPSILON), z1 = (int)Math.floor(bz + EPSILON);
        if (x1-x0 > 2 || z1-z0 > 2 || ((x0-1)>>4) != ((x1+1)>>4) || ((z0-1)>>4) != ((z1+1)>>4))
            return null;
        return new SupportBox(x0, (int)Math.floor(ay - EPSILON), z0, x1, (int)Math.floor(by + EPSILON), z1);
    }
}

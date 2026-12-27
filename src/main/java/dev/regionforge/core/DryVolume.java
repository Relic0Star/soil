package dev.regionforge.core;

/** Bounds already computed by Forge. Upper coordinates are exclusive. */
public final class DryVolume {
    private DryVolume() {}
    public static boolean small(int x0,int x1,int y0,int y1,int z0,int z1) {
        return x0>=-30_000_000 && x1<=30_000_000 && x0<x1 && x1-x0<=3
                && z0>=-30_000_000 && z1<=30_000_000 && z0<z1 && z1-z0<=3
                && y0>=-2048 && y1<=2048 && y0<y1 && y1-y0<=4
                && (x0>>4)==((x1-1)>>4) && (z0>>4)==((z1-1)>>4);
    }
}

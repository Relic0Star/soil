package dev.regionforge.core;

import java.util.*;

final class ChunkDeltaTest {
    private int count;
    private void check(boolean ok) {
        if (!ok) throw new AssertionError("chunk watch delta " + count);
        count++;
    }
    private static boolean covers(int x, int z, int cx, int cz, int view) {
        int a = Math.max(0, Math.abs(x-cx)-1), b = Math.max(0, Math.abs(z-cz)-1);
        int h = Math.max(0, Math.max(a,b)-1);
        return h*h + Math.min(a,b)*Math.min(a,b) < view*view;
    }
    int run() {
        var random = new Random(382009);
        for (int view=2; view<=34; view++) {
            int radius = view, span = view+1;
            var cache = new ChunkDelta(radius, (x,z) -> covers(x,z,0,0,radius));
            check(cache.view() == view);
            for (int dx=-1; dx<=1; dx++) for (int dz=-1; dz<=1; dz++) {
                var change = cache.shift(dx,dz);
                check(change == cache.shift(dx,dz));
                check((dx == 0 && dz == 0) == change.visits().isEmpty());
                for (int repetition=0; repetition<24; repetition++) {
                    int x0 = random.nextInt(3749999)-1874999;
                    int z0 = random.nextInt(3749999)-1874999;
                    int x1 = x0+dx, z1 = z0+dz;
                    var entries = change.visits().iterator();
                    int skipped = 0, add = 0, drop = 0;
                    for (int x=Math.min(x0,x1)-span; x<=Math.max(x0,x1)+span; x++) {
                        for (int z=Math.min(z0,z1)-span; z<=Math.max(z0,z1)+span; z++) {
                            boolean old = covers(x,z,x0,z0,view), next = covers(x,z,x1,z1,view);
                            if (old == next) { skipped++; continue; }
                            var entry = entries.next();
                            check(entry.x()+x0 == x && entry.z()+z0 == z && entry.entering() == next);
                            if (next) add++; else drop++;
                        }
                    }
                    check(!entries.hasNext() && skipped == change.skipped());
                    check(add == drop && add+drop == change.visits().size());
                }
            }
            for (int distance : new int[]{Integer.MIN_VALUE,-2,2,Integer.MAX_VALUE}) {
                check(cache.shift(distance,0) == null && cache.shift(0,distance) == null);
            }
        }
        for (int bad : new int[]{-1,0,1,35,Integer.MAX_VALUE}) {
            try { new ChunkDelta(bad,(x,z)->true); throw new AssertionError("bad radius"); }
            catch (IllegalArgumentException ok) { count++; }
        }
        System.out.println("PASS 7,128 translated watch windows, both signs, 33 radii, all nine moves, exact order");
        return count;
    }
}

package dev.regionforge.core;

/**
 * Immutable four-slot simulation. A publication stops strictly before the
 * first recipe would complete. No stacks, recipes or world references here.
 */
public record CampfireCycle(int a, int b, int c, int d, int mask, int remaining, int steps) {
    public static CampfireCycle begin(int[] progress, int[] total, int mask) {
        if (progress.length != 4 || total.length != 4 || mask < 1 || mask > 15) return null;
        int room = 600;
        for (int i = 0; i < 4; i++) {
            if ((mask & 1 << i) == 0) continue;
            if (total[i] < 2 || progress[i] < 0 || progress[i] >= total[i] - 1) return null;
            room = Math.min(room, total[i] - progress[i] - 1);
        }
        return new CampfireCycle(progress[0],progress[1],progress[2],progress[3],mask,room,0);
    }

    public CampfireCycle advance() {
        if (remaining == 0) return this;
        return new CampfireCycle(a+(mask&1),b+((mask>>1)&1),c+((mask>>2)&1),d+((mask>>3)&1),
                mask,remaining-1,steps+1);
    }

    // Once counters stop, the next pulse belongs to vanilla, including at the 600-step cap.
    public boolean handoffDue(long publishedTicks) {
        return remaining == 0 && publishedTicks > steps;
    }

    public int value(int slot) {
        return switch (slot) {
            case 0 -> a;
            case 1 -> b;
            case 2 -> c;
            case 3 -> d;
            default -> throw new IndexOutOfBoundsException(slot);
        };
    }
}

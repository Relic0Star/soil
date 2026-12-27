package dev.regionforge.core;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Per-level, owner-only timing of entity runs that already passed all admission
 * checks. A trial uses the next real batch exactly once. No task replay, no
 * synthetic ticks, no retained game objects. The selected path may only
 * reduce the set of batches sent to regional workers.
 */
public final class DispatchTuner {
    private static final int PAIRS = 16, RETEST = 600, MAX_GAP = 200;
    private static final long MAX_ELAPSED = 5_000_000_000L;
    private final Bucket[] buckets = new Bucket[8 * 3 * 2 * 4];
    private final LongSupplier nanos;
    private volatile long serialSamples, parallelSamples, serialChoices, parallelChoices, serialRuns, parallelRuns;

    public DispatchTuner() { this(System::nanoTime); }
    DispatchTuner(LongSupplier nanos) { this.nanos = Objects.requireNonNull(nanos); }

    public record Stats(long serialSamples, long parallelSamples, long serialChoices, long parallelChoices,
                        long serialRuns, long parallelRuns) {}
    public Stats stats() {
        return new Stats(serialSamples,parallelSamples,serialChoices,parallelChoices,serialRuns,parallelRuns);
    }
    /** Keep lifetime counters, drop timing history across operator mode changes. */
    public void clear() { Arrays.fill(buckets,null); }

    private static final class Bucket {
        final double[] serial = new double[PAIRS], parallel = new double[PAIRS];
        long last, decided;
        int samples;
        boolean pooled;
        boolean testing() { return samples < PAIRS*2; }
        boolean usePool() {
            if (!testing()) return pooled;
            // P S S P balances steady changes as the world warms up.
            return (samples & 3) == 0 || (samples & 3) == 3;
        }
        void sample(long tick, boolean regional, double cost) {
            (regional ? parallel : serial)[samples/2] = cost;
            if (++samples < PAIRS*2) return;
            int wins=0;
            for (int i=0;i<PAIRS;i++) if (parallel[i]<serial[i]) wins++;
            Arrays.sort(serial);
            Arrays.sort(parallel);
            double s=serial[PAIRS/2-1]+serial[PAIRS/2];
            double p=parallel[PAIRS/2-1]+parallel[PAIRS/2];
            // A 5% tie can round up by one ulp after weight normalization.
            pooled = wins >= 10 && p*20 <= Math.nextUp(s*19);
            decided = tick;
        }
    }

    // Bucket by size, number of independent groups, skew and entity mix.
    // These are the same weights used by RegionPlan: 4 for an animal or
    // villager and 1 for light entities. No identifiers or locations persist.
    private static int key(int size, int groups, long weight, long largest, int villagers) {
        if (size < 2 || groups < 2 || groups > size || weight < size || weight > 4L*size ||
                largest < 1 || largest >= weight || villagers < 0 || villagers > size)
            throw new IllegalArgumentException("Invalid dispatch shape");
        int scale = Math.min(7,32-Integer.numberOfLeadingZeros(size >>> 4));
        int width = Math.min(groups,4)-2;
        int skew = largest*2 > weight ? 1 : 0;
        int mix = villagers > 0 ? (villagers*8L >= size ? 3 : 2) : (weight >= size*3L ? 1 : 0);
        return ((scale*3 + width)*2 + skew)*4 + mix;
    }

    public void run(long tick, int size, int groups, long weight, long largest, int villagers,
                    Runnable parallel, Runnable serial) {
        int key=key(size,groups,weight,largest,villagers);
        Bucket b=buckets[key];
        if (b==null) b=buckets[key]=new Bucket();
        if (tick<b.last || tick-b.last>MAX_GAP || (!b.testing() && tick-b.decided>=RETEST))
            b.samples=0;
        b.last=tick;
        boolean pooled=b.usePool();
        Runnable action=pooled ? parallel : serial;
        if (!b.testing()) {
            action.run();
            if (pooled) parallelRuns++; else serialRuns++;
            return;
        }
        long begin=nanos.getAsLong();
        action.run();
        long elapsed=nanos.getAsLong()-begin;
        if (elapsed <= 0 || elapsed > MAX_ELAPSED) return;
        if (pooled) parallelSamples++; else serialSamples++;
        b.sample(tick,pooled,(double)elapsed/weight);
        if (!b.testing()) {
            if (b.pooled) parallelChoices++; else serialChoices++;
        }
    }
}

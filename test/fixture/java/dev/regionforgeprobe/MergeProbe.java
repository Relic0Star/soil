package dev.regionforgeprobe;

import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.world.entity.item.ItemEntity;

/** Counts actual method entries and normal returns during an rflive observation. */
public final class MergeProbe {
    private static volatile Counts current;

    private static final class Counts {
        final Thread owner = Thread.currentThread();
        final AtomicLong rideTicks = new AtomicLong(), rideWrongOwner = new AtomicLong();
        final AtomicLong heads = new AtomicLong();
        final AtomicLong returns = new AtomicLong();
        final AtomicLong wrongOwner = new AtomicLong();
    }

    private MergeProbe() {}

    public static void start() { current = new Counts(); }
    public static void stop() { current = null; }

    public static void passenger(ItemEntity item) {
        Counts counts = current;
        if (counts == null || !item.isPassenger() || !item.getTags().contains("rf_rider")) return;
        counts.rideTicks.incrementAndGet();
        if (Thread.currentThread() != counts.owner) counts.rideWrongOwner.incrementAndGet();
    }

    public static void head() {
        Counts counts = current;
        if (counts == null) return;
        counts.heads.incrementAndGet();
        if (Thread.currentThread() != counts.owner) counts.wrongOwner.incrementAndGet();
    }

    public static void returned() {
        Counts counts = current;
        if (counts != null) counts.returns.incrementAndGet();
    }

    public static String report() {
        Counts counts = current;
        if (counts == null) return " mergeHeads=0 mergeReturns=0 mergeWrongOwner=0";
        return " mergeHeads=" + counts.heads.get() + " mergeReturns=" + counts.returns.get()
                + " mergeWrongOwner=" + counts.wrongOwner.get()
                + " rideTicks=" + counts.rideTicks.get() + " rideWrongOwner=" + counts.rideWrongOwner.get();
    }
}

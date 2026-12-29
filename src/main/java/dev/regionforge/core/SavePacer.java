package dev.regionforge.core;

import java.util.function.LongSupplier;

/**
 * A bounded lead-in to vanilla's 6000-tick checkpoint. Keeps only positions, never a holder,
 * future or chunk. The ordinary autosave is still responsible for every outstanding change.
 * Called only on the server thread. An individual native write cannot be preempted.
 */
public final class SavePacer {
    public interface Source {
        int size();
        long[] keys();
        boolean write(long key);
    }

    private static final int CAP=65_536, PROBES=48;
    private static final int START=400, MIDDLE=1650, LATE=4800, STOP=5950;
    private final LongSupplier clock;
    private long[] positions;
    private int next, largest, previous, pass, steadyPeak;
    private boolean started, failed;
    private long scans, checked, saved, expired, overBudget, middleScans, middleWrites, lateWrites;

    public SavePacer(LongSupplier clock) { this.clock=clock; }
    public boolean healthy() { return !failed; }
    public int pending() { return positions==null ? 0 : positions.length-next; }
    public int largest() { return largest; }
    public long scans() { return scans; }
    public long checked() { return checked; }
    public long saved() { return saved; }
    public void discard() {
        expired+=pending();
        next=0;
        positions=null;
    }

    public void tick(int tick, Source source) {
        if (source==null || failed) { discard(); return; }
        if (started && previous==tick) return;
        started=true;
        previous=tick;
        int phase=tick%6000;
        if (phase<START || phase>=STOP) { discard(); return; }
        // A burst of exploration just after startup used to wait for the last
        // minute of the checkpoint. Revisit the current map earlier, without
        // rewinding a large sweep that has not yet reached its final keys.
        boolean snapshot=phase==START || (positions==null && (phase==MIDDLE || phase==LATE));
        if (!snapshot && positions==null) return;
        try {
            long start=clock.getAsLong();
            if (snapshot) {
                discard();
                int n=source.size();
                if (n<1 || n>CAP) return;
                long[] keys=source.keys();
                if (keys.length!=n) throw new IllegalStateException("Visible chunk count changed during snapshot");
                positions=keys;
                pass=phase;
                scans++;
                if (pass==MIDDLE) middleScans++;
            }
            int writes=0;
            int limit=pass==START ? 3 : 2;
            long budget=pass==START ? 1_500_000L : 900_000L;
            for (int i=0;i<PROBES && writes<limit && next<positions.length;i++) {
                if (clock.getAsLong()-start>=budget) { overBudget++; break; }
                checked++;
                if (source.write(positions[next++])) { saved++; writes++; }
            }
            largest=Math.max(largest,writes);
            if (pass!=START) steadyPeak=Math.max(steadyPeak,writes);
            if (pass==MIDDLE) middleWrites+=writes;
            if (pass==LATE) lateWrites+=writes;
            if (next==positions.length) discard();
        } catch (RuntimeException ex) {
            failed=true;
            discard();
            throw ex;
        }
    }

    public String status() {
        return "saveScans="+scans+" saveChecks="+checked+" saveWrites="+saved+" savePending="+pending()
                +" savePeak="+largest+" saveExpired="+expired+" saveYields="+overBudget+" saveErrors="+(failed?1:0)
                +" middleScans="+middleScans+" middleWrites="+middleWrites+" lateWrites="+lateWrites+" steadyPeak="+steadyPeak;
    }
}

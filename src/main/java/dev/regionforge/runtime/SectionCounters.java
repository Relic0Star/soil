package dev.regionforge.runtime;

import dev.regionforge.core.PaletteCounts;
import dev.regionforge.core.StartupCheck;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Per-engine diagnostics. No block state, palette, chunk or map is retained. */
public final class SectionCounters {
    private final StartupCheck check = new StartupCheck();
    private final LongAdder fast = new LongAdder(), distinct = new LongAdder(), fallback = new LongAdder();

    public boolean healthy() { return check.healthy(); }

    public Int2IntOpenHashMap table() {
        return new CountingTable(this, !check.ready());
    }

    void applied(int size) {
        distinct.add(size);
        fast.increment();
    }

    public String status(boolean enabled) {
        return "paletteCounts=" + enabled + " paletteHealthy=" + healthy()
                + " paletteChecked=" + check.checked() + " paletteFast=" + fast.sum()
                + " paletteKeys=" + distinct.sum() + " paletteFallback=" + fallback.sum();
    }

    // Restricted to the local variable in PalettedContainer.count on Forge
    // 47.4.32. Its only operations are addTo(id, 1) and then int2IntEntrySet().
    // All other paths keep the original map. In particular this table must
    // never be exposed as a general-purpose map before the final freeze.
    private static final class CountingTable extends Int2IntOpenHashMap {
        private final SectionCounters owner;
        private final boolean verify;
        private PaletteCounts counts = new PaletteCounts();
        private int total;

        CountingTable(SectionCounters owner, boolean verify) {
            this.owner = owner;
            this.verify = verify;
        }

        @Override public int addTo(int id, int increment) {
            var current = counts;
            if (current != null) {
                if (increment == 1 && PaletteCounts.local(id)) {
                    total++;
                    int old = current.increment(id);
                    return verify ? super.addTo(id, 1) : old;
                }
                // A larger palette id can occur late. Replay the local
                // prefix exactly once, then use the stock table throughout.
                finish(current, false);
            }
            return super.addTo(id, increment);
        }

        private void finish(PaletteCounts current, boolean full) {
            counts = null;
            if (!verify) {
                for (int i=0; i<current.size(); i++) {
                    int id = current.key(i);
                    super.addTo(id,current.count(id));
                }
            }
            if (!full) {
                owner.fallback.increment();
            } else if (verify) {
                if (owner.check.checkNext()) {
                    boolean ok = super.size()==current.size();
                    for (int i=0; ok && i<current.size(); i++) {
                        int id = current.key(i);
                        ok = super.get(id)==current.count(id);
                    }
                    owner.check.complete(ok);
                }
            } else {
                owner.applied(current.size());
            }
        }

        @Override public Int2IntMap.FastEntrySet int2IntEntrySet() {
            var current = counts;
            // The detached path has already delivered the original callback
            // and deliberately leaves this temporary table empty.
            if (current != null && total==0) counts=null;
            else if (current != null) finish(current, total==4096);
            return super.int2IntEntrySet();
        }
    }
}

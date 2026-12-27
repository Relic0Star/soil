package dev.regionforge.runtime;

import dev.regionforge.core.PackedSection;
import dev.regionforge.core.StartupCheck;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** A decoder may offer a frequency table for detached packed data. No NBT
 * or game object enters the cache. The exact packed bytes are checked
 * against the final storage, including after data fixes and palette changes. */
public final class PreparedSections {
    private final StartupCheck check=new StartupCheck();
    private final LongAdder offered=new LongAdder(), matched=new LongAdder();
    private final LongAdder used=new LongAdder(), missed=new LongAdder(), failures=new LongAdder();
    private final AtomicInteger busy=new AtomicInteger(), peak=new AtomicInteger();
    private volatile Decoder active;
    private volatile boolean failed;

    public boolean healthy() { return !failed && check.healthy(); }
    public void setEnabled(boolean enabled) {
        if (!enabled) active=null;
        else if (active==null && healthy()) active=new Decoder();
    }
    public Decoder decoder() { return active; }

    public final class Decoder implements Consumer<Optional<CompoundTag>> {
        private final PackedSection.Cache cache=new PackedSection.Cache(2048);
        private Decoder() {}

        @Override public void accept(Optional<CompoundTag> value) {
            if (value.isEmpty() || active!=this || !healthy()) return;
            boolean counting=false;
            try {
                var root=value.get();
                if (!root.contains("sections",Tag.TAG_LIST)) return;
                var sections=root.getList("sections",Tag.TAG_COMPOUND);
                if (sections.size()>64) return;
                for (int i=0;i<sections.size();i++) {
                    var section=sections.getCompound(i);
                    if (!section.contains("block_states",Tag.TAG_COMPOUND)) continue;
                    var states=section.getCompound("block_states");
                    if (!states.contains("data",Tag.TAG_LONG_ARRAY)) continue;
                    int width=states.getList("palette",Tag.TAG_COMPOUND).size();
                    if (active!=this) return;
                    if (width<2 || width>64) continue;
                    if (!counting) {
                        counting=true;
                        peak.accumulateAndGet(busy.incrementAndGet(),Math::max);
                    }
                    if (cache.offer(width,states.getLongArray("data"))) offered.increment();
                }
            } catch (RuntimeException invalid) {
                // The ordinary load owns validation and error handling. A
                // failed optimization must not obscure a successful decode.
                failures.increment();
                failed=true;
            } finally {
                if (counting) busy.decrementAndGet();
            }
        }
    }

    public <T> boolean use(BitStorage input, IntConsumer original, IntFunction<T> valueAt,
                           PalettedContainer.CountConsumer<T> callback, SectionCounters totals) {
        var reader=active;
        if (reader==null || !healthy()) return false;
        int bits=input.getBits();
        if (bits<4 || bits>6) return false;
        var plan=reader.cache.lookup(bits,input.getRaw());
        if (plan==null) { missed.increment(); return false; }
        matched.increment();
        if (!check.ready()) {
            if (!check.checkNext()) return false;
            var witness=new Witness(plan,original);
            input.getAll(witness);
            check.complete(witness.matches());
            // The original table was populated during verification. Its
            // normal iteration will deliver the caller's block counts.
            return true;
        }
        if (active!=reader) return false;
        // Replicate the stock table's first-insertion and iteration order.
        // Values come from the current palette, never the detached NBT.
        var table=new Int2IntOpenHashMap();
        for (int i=0;i<plan.size();i++) {
            int id=plan.key(i);
            table.addTo(id,plan.count(id));
        }
        table.int2IntEntrySet().forEach(entry ->
                callback.accept(valueAt.apply(plan.first(entry.getIntKey())),entry.getIntValue()));
        totals.applied(plan.size());
        used.increment();
        return true;
    }

    private static final class Witness implements IntConsumer {
        private final PackedSection plan;
        private final IntConsumer original;
        private final int[] counts=new int[64];
        private int seen,position;
        private boolean valid=true;
        private Witness(PackedSection plan, IntConsumer original) {
            this.plan=plan;
            this.original=original;
        }
        @Override public void accept(int id) {
            original.accept(id);
            if (!valid) return;
            if (id<0 || id>=counts.length) { valid=false; return; }
            if (counts[id]++==0) {
                if (seen>=plan.size() || plan.key(seen++)!=id || plan.first(id)!=position) valid=false;
            }
            position++;
        }
        private boolean matches() {
            if (!valid || position!=4096 || seen!=plan.size()) return false;
            for(int i=0;i<seen;i++){
                int id=plan.key(i);
                if(counts[id]!=plan.count(id))return false;
            }
            return true;
        }
    }

    public String status(boolean enabled) {
        return "preparedCounts="+enabled+" preparedHealthy="+healthy()
                +" preparedPeak="+peak.get()+" preparedChecked="+check.checked()+" preparedOffered="+offered.sum()
                +" preparedMatches="+matched.sum()+" preparedUsed="+used.sum()
                +" preparedMisses="+missed.sum()+" preparedErrors="+failures.sum();
    }
}

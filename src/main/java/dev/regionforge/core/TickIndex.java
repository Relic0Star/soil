package dev.regionforge.core;

import java.util.Arrays;
import java.util.function.IntPredicate;

/**
 * One bit per position. The index may reject a sample only when neither
 * the block nor its fluid can receive a random tick. No level, palette or
 * block state is retained. Only the primary thread can build or use a page.
 */
public final class TickIndex {
    public static final int BUDGET=16, CAPACITY=32768;
    private static final int SIZE=4096;
    private final Thread owner;
    private final Page[] pages=new Page[CAPACITY];
    private int remaining,cursor;
    private long built,misses,hits,probes,mismatches,blocks,fluids,marks,changes;
    private volatile boolean enabled;

    public TickIndex(Thread owner,boolean active) {
        this.owner=java.util.Objects.requireNonNull(owner);
        setEnabled(active);
    }
    public static int position(int x,int y,int z) {
        return ((x|y|z)&~15)==0 ? (y<<8)|(z<<4)|x : -1;
    }
    // 1.20.1 Level.getBlockRandomPos advances an int, not the world's
    // RandomSource. Only the inner loop with a vertical mask of 15 is eligible.
    static int sample(int state) {
        return ((state>>>2)&15) | ((state>>>6)&240) | ((state>>>10)&3840);
    }
    public static final class Page {
        private volatile long[] words;
        private volatile boolean detached;
        private boolean started;
        private int extra;
        private Page() {}
        public boolean fill(IntPredicate mayTick) {
            if (started || detached) return false;
            started=true;
            var result=new long[SIZE/64];
            for (int pos=0;pos<SIZE;pos++) if (mayTick.test(pos))
                result[pos>>>6]|=1L<<(pos&63);
            if (detached) return false;
            words=result;
            return !detached;
        }
        public boolean inert(int pos) {
            var data=words;
            return data!=null && !detached && pos>=0 && pos<SIZE && (data[pos>>>6]&(1L<<(pos&63)))==0;
        }
        // -1 means run the original loop from its untouched initial state.
        // Every possible 32-bit end state has a distinct non-negative result.
        public long advance(int seed,int speed) {
            var data=words;
            if (data==null || detached || speed<=0 || speed>512) return -1;
            for(int i=0;i<speed;i++) {
                seed=seed*3+1013904223;
                int pos=sample(seed);
                if ((data[pos>>>6]&(1L<<(pos&63)))!=0) return -1;
            }
            return detached ? -1 : Integer.toUnsignedLong(seed);
        }
        public boolean detached() { return detached; }
        public void detach() { detached=true; words=null; }
    }
    public boolean ownerEnabled() { return enabled && Thread.currentThread()==owner; }
    public void tick() { requireOwner(); remaining=BUDGET; }
    public Page open() {
        if (!ownerEnabled() || remaining==0) return null;
        remaining--;
        var old=pages[cursor];
        if (old!=null) old.detach();
        var page=pages[cursor]=new Page();
        cursor=(cursor+1)%CAPACITY;
        built++;
        return page;
    }
    private void requireOwner() {
        if (Thread.currentThread()!=owner) throw new IllegalStateException("tick index owner");
    }
    public void setEnabled(boolean active) {
        requireOwner();
        if (!active) {
            enabled=false;
            for (var page:pages) if (page!=null) page.detach();
            Arrays.fill(pages,null);
            remaining=cursor=0;
        } else if (!enabled && mismatches==0) {
            remaining=BUDGET;
            enabled=true;
        }
    }
    /**
     * A point edit can only make this cache more conservative. Never clear a
     * bit, never inspect the new block (the write may fail), never reuse an
     * incomplete generation. A worker invalidates instead of mutating words.
     */
    public boolean changed(Page page,int position) {
        if (!ownerEnabled() || position<0 || position>=SIZE) {
            page.detach();
            return false;
        }
        long[] data=page.words;
        if (page.detached || data==null) { page.detach(); return false; }
        int word=position>>>6;
        long bit=1L<<(position&63);
        changes++;
        if ((data[word]&bit)==0) {
            // Bound the number of extra positive answers between rebuilds.
            if (page.extra>=64) { page.detach(); return false; }
            data[word]|=bit;
            page.extra++;
            marks++;
        }
        return !page.detached;
    }
    public void miss() { misses++; }
    public void block() { blocks++; }
    public void fluid() { fluids++; }
    public boolean verifyHit() {
        hits++;
        if (hits<=256 || (hits&1023)==0) { probes++;return true; }
        return false;
    }
    public void mismatch() {
        requireOwner();
        mismatches++;
        setEnabled(false);
    }
    public String status() {
        requireOwner();
        return "randomIndex active="+enabled+" indexPages="+built+" indexHits="+hits+
                " indexMisses="+misses+" indexProbes="+probes+" mismatches="+mismatches+
                " indexBlocks="+blocks+" indexFluids="+fluids+" indexEdits="+changes+" indexMarks="+marks;
    }
}

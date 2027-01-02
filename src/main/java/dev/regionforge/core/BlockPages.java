package dev.regionforge.core;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;

/**
 * Lazily decoded entries for frequently read vanilla block-state palettes.
 * The server owner admits pages. A page is unique to one palette generation
 * and is never reassigned or refilled after detach. Late readers can only
 * publish to an obsolete array. No chunk or container reference is retained.
 */
public final class BlockPages {
    public static final int SIZE = 4096, CAPACITY = 512, WARMUP = 512, BUDGET = 16;
    public static final int EXPANDED_CAPACITY = 2048;
    // Clear a reference 96 slots before choosing a victim. At full pressure
    // a page must get a hit in the last six ticks, not just after admission.
    // Even if every page stays hot, new palettes can enter within 13 probes.
    private static final int LOOKAHEAD=96, MAX_SKIPS=12;
    private static final VarHandle ELEMENT = MethodHandles.arrayElementVarHandle(Object[].class);

    public static final class Page {
        private volatile Object[] cells = new Object[SIZE];
        // 0 = no repeat yet, 1 = a hit since the last sweep, 2 = past hit.
        // Concurrent hits may race with aging. This only affects eviction.
        private volatile int usage;
        private Page() {}
        public Object[] cells() { return cells; }
        public void detach() { cells = null; }
        public Object read(Object[] array, int index) {
            Object value = ELEMENT.getAcquire(array,index);
            if (value != null && usage != 1) usage = 1;
            return value;
        }
        public void remember(Object[] array, int index, Object value) {
            ELEMENT.setRelease(array,index,value);
        }
    }

    private final Thread owner;
    private final Page[] recent;
    private final boolean retention;
    private int cursor, remaining, skips;
    private long created, evicted, limited, saved;
    private volatile boolean active;

    public BlockPages(Thread owner, boolean enabled) {
        this(owner, enabled, false);
    }
    public BlockPages(Thread owner, boolean enabled, boolean retention) {
        this(owner,enabled,retention,false);
    }
    public BlockPages(Thread owner, boolean enabled, boolean retention, boolean expanded) {
        this.owner = java.util.Objects.requireNonNull(owner);
        this.retention = retention;
        this.recent = new Page[expanded ? EXPANDED_CAPACITY : CAPACITY];
        setEnabled(enabled);
    }
    public boolean ownerEnabled() { return active && Thread.currentThread()==owner; }
    public void setEnabled(boolean value) {
        if (Thread.currentThread()!=owner) throw new IllegalStateException("block page owner");
        if (!value) {
            active = false;
            for (Page p : recent) if (p!=null) p.detach();
            Arrays.fill(recent,null);
            cursor = skips = 0;
            remaining = 0;
        } else if (!active) {
            remaining = BUDGET;
            active = true;
        }
    }
    public void tick() {
        if (Thread.currentThread()!=owner) throw new IllegalStateException("block page owner");
        remaining = BUDGET;
    }
    public Page open() {
        if (!ownerEnabled()) return null;
        // Charge every inspected slot against the same owner budget, even
        // on a second chance. No scan can run for more than BUDGET probes.
        while (remaining>0) {
            remaining--;
            int slot=cursor;
            cursor=(slot+1)%recent.length;
            var old=recent[slot];
            if (retention) {
                var ahead=recent[(slot+LOOKAHEAD)%recent.length];
                if (ahead!=null && ahead.usage==1) ahead.usage=2;
                if (old!=null && old.cells()!=null && old.usage==1 && skips<MAX_SKIPS) {
                    skips++;
                    saved++;
                    continue;
                }
                skips=0;
            }
            if (old!=null && old.cells()!=null) { old.detach(); evicted++; }
            var page=recent[slot]=new Page();
            created++;
            return page;
        }
        limited++;
        return null;
    }
    public String status() {
        if (Thread.currentThread()!=owner) throw new IllegalStateException("block page owner");
        int live=0, reused=0;
        for (Page p:recent) if(p!=null && p.cells()!=null) { live++; if(p.usage!=0) reused++; }
        return "blockPages="+active+" blockPageLimit="+recent.length
                +" blockPageExpanded="+(active&&recent.length==EXPANDED_CAPACITY)+" blockPageCreated="+created+" blockPageLive="+live+" blockPageReused="+reused
                +" blockPageEvicted="+evicted+" blockPageLimited="+limited
                +" blockPageProtected="+(active && retention)+" blockPageSaved="+saved;
    }
}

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
    private static final VarHandle ELEMENT = MethodHandles.arrayElementVarHandle(Object[].class);

    public static final class Page {
        private volatile Object[] cells = new Object[SIZE];
        private volatile boolean used;
        private Page() {}
        public Object[] cells() { return cells; }
        public void detach() { cells = null; }
        public Object read(Object[] array, int index) {
            Object value = ELEMENT.getAcquire(array,index);
            if (value != null && !used) used = true;
            return value;
        }
        public void remember(Object[] array, int index, Object value) {
            ELEMENT.setRelease(array,index,value);
        }
    }

    private final Thread owner;
    private final Page[] recent = new Page[CAPACITY];
    private int cursor, remaining;
    private long created, evicted, limited;
    private volatile boolean active;

    public BlockPages(Thread owner, boolean enabled) {
        this.owner = java.util.Objects.requireNonNull(owner);
        setEnabled(enabled);
    }
    public boolean ownerEnabled() { return active && Thread.currentThread()==owner; }
    public void setEnabled(boolean value) {
        if (Thread.currentThread()!=owner) throw new IllegalStateException("block page owner");
        if (!value) {
            active = false;
            for (Page p : recent) if (p!=null) p.detach();
            Arrays.fill(recent,null);
            cursor = 0;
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
        if (remaining==0) { limited++; return null; }
        remaining--;
        var old=recent[cursor];
        if (old!=null && old.cells()!=null) { old.detach(); evicted++; }
        var page = recent[cursor] = new Page();
        cursor = (cursor+1)%CAPACITY;
        created++;
        return page;
    }
    public String status() {
        if (Thread.currentThread()!=owner) throw new IllegalStateException("block page owner");
        int live=0, reused=0;
        for (Page p:recent) if(p!=null && p.cells()!=null) { live++; if(p.used) reused++; }
        return "blockPages="+active+" blockPageCreated="+created+" blockPageLive="+live+" blockPageReused="+reused
                +" blockPageEvicted="+evicted+" blockPageLimited="+limited;
    }
}

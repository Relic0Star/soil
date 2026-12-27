package dev.regionforge.core;

import java.util.concurrent.atomic.AtomicInteger;

/** The first 128 successes still run the stock check. A mismatch disables
 * the shortcut for this engine, even after a mode switch. */
public final class StartupCheck {
    private static final int LIMIT=128;
    private final AtomicInteger reserved=new AtomicInteger(), checked=new AtomicInteger();
    private volatile boolean failed;
    public boolean checkNext() {
        return !failed && reserved.get()<LIMIT && reserved.getAndIncrement()<LIMIT;
    }
    public void complete(boolean equal) {
        if(!equal)failed=true;
        checked.incrementAndGet();
    }
    // First acquire the last completion. Its failure flag (and those of
    // every preceding completion) must be visible before approving a skip.
    public boolean ready() { return checked.get()==LIMIT && !failed; }
    public boolean healthy() { return !failed; }
    public int checked() { return checked.get(); }
}

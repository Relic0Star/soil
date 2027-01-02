package dev.soil.contract;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Server-thread shutdown request. Each terminal result is reported by step only once. */
public final class QuietShutdown {
    public enum State { IDLE, WAITING, READY, CANCELLED, EXPIRED }
    private static final long MIN_TICKS=60;
    private static final long MIN_NANOS=TimeUnit.SECONDS.toNanos(3);
    private static final long MAX_NANOS=TimeUnit.SECONDS.toNanos(45);
    private long startTick,startNanos,startAdmissions;
    private boolean waiting;

    public boolean begin(long tick,long nanoTime,long admissions) {
        if (waiting) return false;
        startTick=tick;
        startNanos=nanoTime;
        startAdmissions=admissions;
        waiting=true;
        return true;
    }

    public State step(long tick,long nanoTime,long admissions,boolean empty,boolean idle) {
        return step(tick,nanoTime,admissions,empty,()->idle);
    }
    public long ticks(long tick) { return tick-startTick; }
    public long elapsedMillis(long now) { return TimeUnit.NANOSECONDS.toMillis(now-startNanos); }
    public State step(long tick,long nanoTime,long admissions,boolean empty,BooleanSupplier quiesce) {
        if (!waiting) return State.IDLE;
        // Compare elapsed intervals so both monotonic counters can wrap.
        long elapsed=nanoTime-startNanos;
        State result;
        if (!empty || admissions!=startAdmissions) result=State.CANCELLED;
        else if (elapsed>=MAX_NANOS) result=State.EXPIRED;
        else if (tick-startTick>=MIN_TICKS && elapsed>=MIN_NANOS && quiesce.getAsBoolean()) result=State.READY;
        else return State.WAITING;
        waiting=false;
        return result;
    }

    public boolean cancel() {
        boolean active=waiting;
        waiting=false;
        return active;
    }

    public boolean waiting() { return waiting; }
}

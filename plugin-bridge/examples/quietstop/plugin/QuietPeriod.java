package example.quietstop;

import java.util.concurrent.TimeUnit;

final class QuietPeriod {
    enum Result { WAIT, CANCEL, READY }
    private long started,arrivals;
    private int ticks;
    private boolean active;
    boolean active() { return active; }
    void start(long nanoTime,long generation) {
        if (active) throw new IllegalStateException("Already waiting");
        started=nanoTime;
        arrivals=generation;
        ticks=0;
        active=true;
    }
    void cancel() { active=false; }
    Result tick(long nanoTime,long generation,boolean occupied) {
        if (!active) return Result.CANCEL;
        if (occupied || generation!=arrivals) {
            active=false;
            return Result.CANCEL;
        }
        if (++ticks<60 || nanoTime-started<TimeUnit.SECONDS.toNanos(3)) return Result.WAIT;
        active=false;
        return Result.READY;
    }
}

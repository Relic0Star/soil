package dev.regionforge.core;

/** Owner-only quota for the next pass, applied separately to intake and delivery. */
final class ClockBudget {
    static final long TARGET_NANOS = 2_000_000L;
    private final int maximum;
    private volatile int quota; // diagnostics may run off-owner
    private int overruns;

    ClockBudget(int maximum) {
        this.maximum = maximum;
        reset();
    }

    int current() { return quota; }

    void reset() {
        quota = maximum;
        overruns = 0;
    }

    void observe(long elapsedNanos, int captures, int deliveries) {
        observe(elapsedNanos, captures, deliveries, TARGET_NANOS);
    }

    void observe(long elapsedNanos, int captures, int deliveries, long target) {
        if (elapsedNanos <= 0 || (captures == 0 && deliveries == 0)) return;
        // A cheap intake-only pass cannot establish that commits recovered.
        int sampled = (captures > 0 ? 1 : 0) | (deliveries > 0 ? 2 : 0);
        if (elapsedNanos >= target) {
            if ((overruns & sampled) == 0) { overruns |= sampled; return; }
            quota = Math.max(1, quota / 2);
        } else if (elapsedNanos < target / 2) {
            quota += Math.min(maximum - quota, Math.max(1, quota / 4));
        }
        overruns &= ~sampled;
    }
}

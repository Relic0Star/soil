package dev.regionforge.core;

import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.function.LongSupplier;

/** Server owner only. Read cumulative CPU counters once per wall second.
 * No thread scans, stack snapshots, remote monitoring or per-task timers.
 * The process reading already includes the main thread and all the pools. */
public final class CpuUsage {
    private static final long SECOND = 1_000_000_000L;
    private static final String[] NAMES = {"jvm", "main", "region", "clock", "dimension", "decode"};
    private final long[] time = new long[61];
    private final long[][] totals = new long[NAMES.length][time.length];
    private final LongSupplier[] read;
    private int latest = -1, count;

    public CpuUsage(Thread owner, LongSupplier region, LongSupplier clock, LongSupplier dimension, LongSupplier decode) {
        this(CpuUsage::processNanos, () -> threadNanos(owner.getId()), region, clock, dimension, decode);
    }
    CpuUsage(LongSupplier... read) {
        if (read.length != NAMES.length) throw new IllegalArgumentException("CPU counters");
        this.read = read;
    }

    private static long processNanos() {
        var os = ManagementFactory.getOperatingSystemMXBean();
        return os instanceof com.sun.management.OperatingSystemMXBean bean ? bean.getProcessCpuTime() : -1;
    }
    static long threadNanos(long id) {
        try {
            var bean = ManagementFactory.getThreadMXBean();
            return bean.isThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled() ? bean.getThreadCpuTime(id) : -1;
        } catch (RuntimeException | LinkageError unavailable) { return -1; }
    }

    public void sample(long now) {
        if (count > 0 && now - time[latest] < SECOND) return;
        latest = (latest + 1) % time.length;
        time[latest] = now;
        count = Math.min(count + 1, time.length);
        for (int k = 0; k < read.length; k++) {
            try { totals[k][latest] = read[k].getAsLong(); }
            catch (RuntimeException | LinkageError unavailable) { totals[k][latest] = -1; }
        }
    }

    // A reset or missing counter invalidates only its own column. Do not
    // bridge gaps or turn an unavailable platform measurement into zero.
    private String cores(long[] values, int first, long elapsed) {
        for (int i = first; i != latest; i = (i + 1) % time.length)
            if (values[i] < 0 || values[(i + 1) % time.length] < values[i]) return "na";
        return String.format(Locale.ROOT, "%.3f", (values[latest] - values[first]) / (double) elapsed);
    }
    public String describe(int seconds) {
        if (seconds < 1 || seconds > 60) throw new IllegalArgumentException("CPU window");
        String prefix = "cpu targetSeconds=" + seconds;
        if (count < 2) return prefix + " samples=0 collecting";
        int first = latest, n = 0;
        while (n + 1 < count && time[latest] - time[first] < seconds * SECOND) {
            first = (first + time.length - 1) % time.length;
            n++;
        }
        long elapsed = time[latest] - time[first];
        var out = new StringBuilder(prefix).append(" samples=").append(n).append(" elapsedMs=").append(elapsed / 1_000_000);
        for (int k = 0; k < NAMES.length; k++)
            out.append(' ').append(NAMES[k]).append("Cores=").append(cores(totals[k], first, elapsed));
        return out.toString();
    }
}

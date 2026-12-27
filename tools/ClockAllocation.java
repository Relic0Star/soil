import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import java.lang.management.ManagementFactory;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class ClockAllocation {
    public static void main(String[] args) throws Exception {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemorySupported()) throw new UnsupportedOperationException();
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        var owner = Thread.currentThread();
        var pos = new RegionMailbox.Location<>("main", 0, 0);
        int n = args.length == 0 ? 4096 : Integer.parseInt(args[0]);
        if (n < 1 || n > 65536) throw new IllegalArgumentException("Expected 1 to 65536 residents");
        int warmup = 40, pulses = 100;
        try (var clock = new IndependentRegions<String>(1, 4, n, 1, owner.getThreadGroup())) {
            var enter = new CountDownLatch(1);
            var ready = new CountDownLatch(1);
            var done = new CountDownLatch(1);
            long[] sample = new long[3];
            long[] calls = new long[1];
            clock.attach(pos, false, old -> {
                if (++calls[0] == 1) {
                    enter.countDown();
                    try {
                        if (!ready.await(5, TimeUnit.SECONDS)) throw new AssertionError("late attach");
                    } catch (InterruptedException e) { throw new AssertionError(e); }
                }
                if (calls[0] == 5) bean.getCurrentThreadAllocatedBytes();
                if (calls[0] == warmup) {
                    sample[0] = bean.getCurrentThreadAllocatedBytes();
                    sample[2] = clock.residents().ticks();
                }
                if (calls[0] == warmup + pulses) {
                    sample[1] = bean.getCurrentThreadAllocatedBytes();
                    sample[2] = clock.residents().ticks() - sample[2];
                    done.countDown();
                }
                return !old;
            }).orElseThrow();
            if (!enter.await(5, TimeUnit.SECONDS)) throw new AssertionError("worker stalled");
            for (int i = 1; i < n; i++) clock.attach(pos, false, old -> !old).orElseThrow();
            ready.countDown();
            if (!done.await(25, TimeUnit.SECONDS) || sample[1] <= sample[0] || sample[2] != (long)n*pulses)
                throw new AssertionError("incomplete or unsupported measurement");
            System.out.printf("%d residents x %d pulses = %d steps, %.2f bytes/pulse, %.3f bytes/step%n",
                    n, pulses, sample[2], (sample[1] - sample[0]) / (double)pulses,
                    (sample[1] - sample[0]) / (double)sample[2]);
        }
    }
}

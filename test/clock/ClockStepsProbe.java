package dev.regionforge.core;

import com.sun.management.ThreadMXBean;
import dev.regionforge.api.RegionTask.Outcome;
import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** One worker and one cell per scene. Sample at the same point in two pulses
 * to include each requeue and next wave, excluding setup and terminal delivery. */
public final class ClockStepsProbe {
    private static final int WARMUP = 12, SAMPLE = 40, STEPS = WARMUP + SAMPLE + 1;
    private final Thread owner = Thread.currentThread();
    private final RegionMailbox.Location<String> position = new RegionMailbox.Location<>("world", 0, 0);
    private final ThreadMXBean meter;
    private final int jobs;
    private Thread worker;
    private int captures, processed, commits, callbacks;
    private boolean badCallback;
    private long startBytes = -1, endBytes = -1, startNs, wallNs;

    private ClockStepsProbe(ThreadMXBean meter, int jobs) {
        this.meter = meter;
        this.jobs = jobs;
    }

    private final class Job implements RegionMailbox.Work<String> {
        final int index;
        int runs;
        Job(int index) { this.index = index; }
        @Override public RegionMailbox.Location<String> capture() {
            if (Thread.currentThread() != owner || captures++ != index) throw new AssertionError("capture order");
            return position;
        }
        @Override public void compute() {
            if (Thread.currentThread() != worker || processed++ != runs * jobs + index)
                throw new AssertionError("worker or step order");
            if (index == 0) {
                if (runs == 0) meter.getCurrentThreadAllocatedBytes();
                if (runs == WARMUP) {
                    startBytes = meter.getCurrentThreadAllocatedBytes();
                    startNs = System.nanoTime();
                } else if (runs == WARMUP + SAMPLE) {
                    wallNs = System.nanoTime() - startNs;
                    endBytes = meter.getCurrentThreadAllocatedBytes();
                }
            }
            runs++;
        }
        @Override public boolean commit() {
            return Thread.currentThread() == owner && runs == STEPS && commits++ == index;
        }
        void completed(Outcome result, Throwable error) {
            if (Thread.currentThread() != owner || error != null || result != Outcome.COMMITTED || callbacks++ != index)
                badCallback = true;
        }
    }

    private void run() throws InterruptedException {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var clock = new IndependentRegions<String>(1, 4, jobs, jobs, owner.getThreadGroup())) {
            try {
                // Admit the full cell before the first transient wave can start.
                clock.simulate(position, 0, n -> {
                    worker = Thread.currentThread();
                    entered.countDown();
                    try {
                        if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("late setup");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                    return n + 1;
                }, 1).orElseThrow();
                if (!entered.await(5, TimeUnit.SECONDS) || worker == owner) throw new AssertionError("missing worker");
                for (int i = 0; i < jobs; i++) {
                    var job = new Job(i);
                    clock.submit(job, STEPS).result().whenComplete(job::completed);
                }
                clock.drain();
                if (captures != jobs || clock.stats().pending() != jobs) throw new AssertionError("incomplete intake");
            } finally { release.countDown(); }

            long start = System.nanoTime();
            while (clock.stats().ready() < jobs) {
                if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(15))
                    throw new AssertionError("step timeout " + clock.stats());
                Thread.sleep(2);
            }
            clock.drain();
            var state = clock.stats();
            if (state.pending() != 0 || state.ready() != 0 || state.failed() != 0 || state.rejected() != 0
                    || state.committed() != jobs || state.steps() != jobs * STEPS || processed != jobs * STEPS
                    || state.pulses() != STEPS + 1 || clock.residents().ticks() != 1
                    || commits != jobs || callbacks != jobs || badCallback)
                throw new AssertionError("incorrect steps or delivery " + state);
            if (startBytes < 0 || endBytes < startBytes || wallNs <= 0) throw new AssertionError("invalid sample");
            long bytes = endBytes - startBytes;
            System.out.printf(Locale.ROOT,
                    "{\"workers\":1,\"cells\":1,\"jobsPerCell\":%d,\"warmupPulses\":%d,\"samplePulses\":%d,"
                    + "\"sampleSteps\":%d,\"workerBytes\":%d,\"workerBytesPerStep\":%.6f,\"wallNs\":%d,"
                    + "\"totalSteps\":%d,\"commits\":%d,\"ownerCallbacks\":%d,\"pendingFinal\":%d}%n",
                    jobs, WARMUP, SAMPLE, jobs * SAMPLE, bytes, (double) bytes / (jobs * SAMPLE), wallNs,
                    state.steps(), commits, callbacks, state.pending());
        }
    }

    public static void main(String[] args) throws InterruptedException {
        if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean meter)
                || !meter.isThreadAllocatedMemorySupported()) throw new UnsupportedOperationException("allocation meter");
        if (!meter.isThreadAllocatedMemoryEnabled()) meter.setThreadAllocatedMemoryEnabled(true);
        for (int jobs : new int[]{128, 256}) new ClockStepsProbe(meter, jobs).run();
    }
}

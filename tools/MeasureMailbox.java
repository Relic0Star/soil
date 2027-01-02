import dev.regionforge.api.RegionTask;
import dev.regionforge.core.BarrierPool;
import dev.regionforge.core.RegionMailbox;

import java.lang.management.ManagementFactory;
import java.util.*;

/**
 * Standalone JDK 17 comparison of the ordinary mailbox path. Use the same file
 * with each version's independently compiled test classes. Excludes world I/O.
 * Counts allocation by the draining thread only. Wall time includes the barrier.
 */
public final class MeasureMailbox {
    private static final int ROUNDS = 15;
    private static volatile int result;
    private record Scene(String name, int width, int tasks, boolean parallel, int stride) {}

    private static final class Job implements RegionMailbox.Work<String> {
        private final int index;
        private final RegionMailbox.Location<String> position;
        private final Batch batch;
        private int snapshot, answer;

        Job(int i, int stride, Batch batch) {
            this.index = i;
            this.position = new RegionMailbox.Location<>("world", i * stride, 0);
            this.batch = batch;
        }
        public RegionMailbox.Location<String> capture() {
            if (batch.captures++ != index || batch.commits != 0) throw new AssertionError("capture order");
            snapshot = batch.seed + index;
            return position;
        }
        public void compute() { answer = Integer.rotateLeft(snapshot * 0x7f4a7c15, 11); }
        public boolean commit() {
            if (batch.captures != batch.jobs.length || batch.commits++ != index
                    || answer != Integer.rotateLeft((batch.seed + index) * 0x7f4a7c15, 11))
                throw new AssertionError("incorrect result or order");
            batch.digest = batch.digest * 31 + answer;
            return true;
        }
    }
    private static final class Batch {
        int seed, captures, commits, digest;
        final Job[] jobs;
        Batch(Scene s) {
            jobs = new Job[s.tasks];
            for (int i = 0; i < s.tasks; i++) jobs[i] = new Job(i, s.stride, this);
        }
        void run(RegionMailbox<String> box, boolean parallel) {
            seed++;
            captures = commits = 0;
            for (Job job : jobs) box.submit(job);
            box.drain(parallel);
            if (commits != jobs.length) throw new AssertionError("missing commit");
        }
        void verify(RegionMailbox<String> box, boolean parallel) {
            captures = commits = 0;
            var tickets = new ArrayList<RegionTask>();
            for (Job job : jobs) tickets.add(box.submit(job));
            box.drain(parallel);
            for (var ticket : tickets) {
                var future = ticket.result().toCompletableFuture();
                if (!future.isDone() || future.join() != RegionTask.Outcome.COMMITTED)
                    throw new AssertionError("incorrect outcome");
            }
        }
    }
    private static void measure(Scene s, com.sun.management.ThreadMXBean meter, boolean print) {
        int reps = switch (s.name) {
            case "parallel" -> 320;
            case "one" -> 12000;
            default -> Math.max(128, 12000 / s.tasks);
        };
        var wall = new double[ROUNDS];
        var bytes = new double[ROUNDS];
        var batch = new Batch(s);
        try (var pool = new BarrierPool("bench", s.width, Thread.currentThread().getThreadGroup());
             var box = new RegionMailbox<String>(pool, 4, 256, 256)) {
            batch.verify(box, s.parallel);
            for (int r = -5; r < ROUNDS; r++) {
                long allocated = meter.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                for (int i = 0; i < reps; i++) batch.run(box, s.parallel);
                long nanos = System.nanoTime() - start;
                long delta = meter.getCurrentThreadAllocatedBytes() - allocated;
                result = batch.digest;
                if (r < 0) continue;
                wall[r] = (double)nanos / reps;
                bytes[r] = (double)delta / reps;
            }
            long expected = s.name.equals("parallel") ? (long)(ROUNDS + 5) * reps + 1 : 0;
            if (box.pending() != 0 || pool.stats().batches() != expected) throw new AssertionError("dispatch");
        }
        Arrays.sort(wall);
        Arrays.sort(bytes);
        if (print) System.out.printf(Locale.ROOT, "%s %d %d %d %.1f %.1f%n",
                s.name, s.tasks, reps, batch.digest, wall[ROUNDS/2], bytes[ROUNDS/2]);
    }
    public static void main(String[] args) {
        if (!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean)
                || !bean.isThreadAllocatedMemorySupported()) throw new IllegalStateException("allocation metrics unavailable");
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        System.out.println("scenario tasks reps fingerprint ns/batch owner-bytes/batch");
        var scenes = List.of(new Scene("one", 2, 1, true, 0), new Scene("serial16", 2, 16, false, 64),
                new Scene("serial128", 2, 128, false, 64), new Scene("width1", 1, 32, true, 64),
                new Scene("dense", 2, 32, true, 0), new Scene("parallel", 2, 16, true, 64));
        for (int pass = 0; pass < 2; pass++)
            for (var scene : scenes) measure(scene, bean, pass == 1);
    }
}

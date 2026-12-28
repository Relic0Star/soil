package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.ThreadFactory;
import java.util.function.LongUnaryOperator;

/** A factory owns only its live workers. Snapshot and retirement use the
 * same monitor, so the final CPU reading is charged exactly once. No game code
 * runs under this monitor. */
final class WorkerThreads implements ThreadFactory {
    private final String prefix;
    private final ThreadGroup group;
    private final ClassLoader loader = Thread.currentThread().getContextClassLoader();
    private final LongUnaryOperator read;
    private final boolean scoped;
    private final Set<Thread> live = new HashSet<>();
    private long retired;
    private int serial;
    private boolean lost;

    WorkerThreads(String prefix, ThreadGroup group) {
        this(prefix, group, CpuUsage::threadNanos, false);
    }
    WorkerThreads(String prefix, ThreadGroup group, LongUnaryOperator read) {
        this(prefix, group, read, false);
    }
    static WorkerThreads forBarrier(String prefix, ThreadGroup group) {
        return new WorkerThreads(prefix, group, CpuUsage::threadNanos, true);
    }
    private WorkerThreads(String prefix, ThreadGroup group, LongUnaryOperator read, boolean scoped) {
        this.scoped = scoped;
        this.prefix = prefix;
        this.group = group;
        this.read = read;
    }

    @Override public synchronized Thread newThread(Runnable job) {
        Objects.requireNonNull(job);
        Runnable tracked = () -> {
            var self = Thread.currentThread();
            synchronized (this) { live.add(self); }
            try { job.run(); }
            finally { retire(self); }
        };
        String name = prefix + "-" + ++serial;
        var thread = scoped ? WorkerScope.newThread(group, tracked, name) : new Thread(group, tracked, name);
        thread.setDaemon(true);
        thread.setContextClassLoader(loader);
        return thread;
    }

    private synchronized void retire(Thread thread) {
        live.remove(thread);
        long last = read.applyAsLong(thread.getId());
        if (last < 0) lost = true;
        else retired += last;
    }

    synchronized long cpuNanos() {
        if (lost) { lost = false; return -1; }
        long sum = retired;
        for (Thread thread : live) {
            long n = read.applyAsLong(thread.getId());
            if (n < 0) return -1;
            sum += n;
        }
        return sum;
    }
}

package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.LongUnaryOperator;

/** A factory owns only its live workers. Snapshot and retirement use the
 * same monitor, so the final CPU reading is charged exactly once. No game code
 * runs under this monitor. */
final class WorkerThreads implements ThreadFactory {
    private final String prefix;
    private final ThreadGroup group;
    private final ClassLoader loader = Thread.currentThread().getContextClassLoader();
    private final LongUnaryOperator read;
    private enum Kind { NORMAL, BARRIER, CLOCK, DECODE }
    private final Kind kind;
    private final Set<Thread> starting = Collections.newSetFromMap(new IdentityHashMap<>());
    private volatile int started;
    private final ThreadLocal<Boolean> inDecoder = new ThreadLocal<>();
    private int replacements;
    private final Set<Thread> live = new HashSet<>();
    private long retired;
    private int serial;
    private boolean lost;

    WorkerThreads(String prefix, ThreadGroup group) {
        this(prefix, group, CpuUsage::threadNanos, Kind.NORMAL);
    }
    WorkerThreads(String prefix, ThreadGroup group, LongUnaryOperator read) {
        this(prefix, group, read, Kind.NORMAL);
    }
    static WorkerThreads forBarrier(String prefix, ThreadGroup group) {
        return new WorkerThreads(prefix, group, CpuUsage::threadNanos, Kind.BARRIER);
    }
    static WorkerThreads forDecode(ThreadGroup group) {
        return new WorkerThreads("RegionForge-Decode", group, CpuUsage::threadNanos, Kind.DECODE);
    }
    static WorkerThreads forClock(String prefix, ThreadGroup group) {
        return new WorkerThreads(prefix, group, CpuUsage::threadNanos, Kind.CLOCK);
    }
    private WorkerThreads(String prefix, ThreadGroup group, LongUnaryOperator read, Kind kind) {
        this.kind = kind;
        this.prefix = prefix;
        this.group = group;
        this.read = read;
    }

    // A pool counts a worker before its constructor (including childValue) succeeds.
    // Reserve each free slot independently. A caller must not queue behind its own launch.
    boolean tryExecute(ThreadPoolExecutor executor, Runnable task) {
        int width = executor.getCorePoolSize();
        if (started >= width) {
            executor.execute(task);
            return true;
        }
        var caller = Thread.currentThread();
        synchronized (this) {
            if (started + starting.size() >= width || !starting.add(caller)) return false;
        }
        boolean accepted = false;
        try {
            executor.execute(task);
            accepted = true;
            return true;
        } finally {
            synchronized (this) {
                starting.remove(caller);
                if (accepted) started++;
            }
        }
    }

    boolean inDecoder() { return inDecoder.get() != null; }
    boolean decodersReady(int width) { return started >= width; }

    // Debit before the executor exposes the vacancy, even if start() has not yet returned.
    synchronized void replacingDecoder() {
        started--;
        replacements++;
    }

    @Override public Thread newThread(Runnable job) {
        Objects.requireNonNull(job);
        Runnable tracked = () -> {
            var self = Thread.currentThread();
            synchronized (this) { live.add(self); }
            try { job.run(); }
            finally { retire(self); }
        };
        String name;
        boolean own = kind == Kind.DECODE && inDecoder();
        boolean inherit = !own;
        synchronized (this) {
            name = prefix + "-" + ++serial;
            if (kind == Kind.DECODE && replacements != 0) {
                replacements--;
                inherit = false;
            }
        }
        // InheritableThreadLocal callbacks may wait for a worker in this same factory.
        var thread = switch (kind) {
            case NORMAL -> new Thread(group, tracked, name);
            case BARRIER -> WorkerScope.newThread(group, tracked, name);
            // A decoder replacing a failed peer must not inherit its failing thread locals.
            case DECODE -> {
                if (!own) inDecoder.set(true);
                try {
                    yield new Thread(group, tracked, name, 0L, inherit) {
                        @Override public void start() {
                            super.start();
                            synchronized (WorkerThreads.this) { started++; }
                        }
                        @Override public void run() {
                            inDecoder.set(true);
                            try { super.run(); }
                            finally { inDecoder.remove(); }
                        }
                    };
                } finally { if (!own) inDecoder.remove(); }
            }
            // InheritableThreadLocal.childValue can reenter the clock before admission finishes.
            case CLOCK -> new Thread(group, tracked, name, 0L, false);
        };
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

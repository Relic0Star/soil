package dev.regionforge.core;

import java.util.Objects;

/**
 * A lease visible only on its own barrier worker for the duration of a job.
 * All fields below are read and written solely by the current thread.
 * Ordinary threads, including the level coordinator, have no storage here.
 */
public final class WorkerScope<T> {
    private static final class Worker extends Thread {
        WorkerScope<?> key;
        Object value;

        Worker(ThreadGroup group, Runnable action, String name) {
            super(group, action, name);
        }
    }

    static Thread newThread(ThreadGroup group, Runnable action, String name) {
        return new Worker(group, action, name);
    }

    /** The key identity is also the type witness for the value. */
    @SuppressWarnings("unchecked")
    public T current() {
        if (Thread.currentThread() instanceof Worker w && w.key == this) return (T) w.value;
        return null;
    }

    public void run(T value, Runnable job) {
        Objects.requireNonNull(value);
        Objects.requireNonNull(job);
        if (!(Thread.currentThread() instanceof Worker w))
            throw new IllegalStateException("Outside a barrier worker");
        // Another consumer cannot hide an active live-world lease.
        if (w.key != null && w.key != this) throw new IllegalStateException("Conflicting worker scope");
        Object previous = w.value;
        w.key = this;
        w.value = value;
        try { job.run(); }
        finally {
            w.value = previous;
            if (previous == null) w.key = null;
        }
    }
}

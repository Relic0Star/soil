package dev.regionforge.core;

import java.util.*;
import java.util.function.Predicate;

/**
 * The level owner keeps the unchanged source until it has restored the queue.
 * A worker receives only Work, never the live source or the owner wrapper.
 */
public final class PreparedQueue<T> extends AbstractQueue<T> {
    /**
     * Check exact types before making even a size or iterator call. The outer
     * priority queue and the ready deque may both be replaced by a mod.
     */
    public static boolean supportsTickQueues(Queue<?> containers, Comparator<?> order, Queue<?> ready) {
        return containers != null && containers.getClass() == PriorityQueue.class
                && ready != null && ready.getClass() == ArrayDeque.class
                && order != null && ((PriorityQueue<?>) containers).comparator() == order;
    }

    /** Static so it cannot capture the owner or the original PriorityQueue. */
    public static final class Work<T> {
        private PriorityQueue<T> heap;
        private final ArrayDeque<T> due;
        private int prefix;
        private boolean computed;

        private Work(PriorityQueue<T> source) {
            heap = new PriorityQueue<>(source);
            due = new ArrayDeque<>(Math.min(32, source.size()));
        }

        public void prepare(Predicate<? super T> eligible) {
            if (computed) throw new IllegalStateException("One preparation per snapshot");
            computed = true;
            try {
                while (!heap.isEmpty() && eligible.test(heap.element())) due.addLast(heap.remove());
            } finally {
                prefix = due.size();
            }
        }
    }

    private final PriorityQueue<T> source;
    private final Work<T> work;

    public PreparedQueue(PriorityQueue<T> source) {
        if (source.getClass() != PriorityQueue.class) throw new IllegalArgumentException("Custom priority queue");
        this.source = source;
        this.work = new Work<>(source);
    }

    public Work<T> work() { return work; }
    public void prepare(Predicate<? super T> eligible) { work.prepare(eligible); }
    public int prepared() { return work.due.size(); }
    @Override public T peek() { return work.due.isEmpty() ? work.heap.peek() : work.due.getFirst(); }
    @Override public T poll() { return work.due.isEmpty() ? work.heap.poll() : work.due.removeFirst(); }
    @Override public int size() { return work.due.size() + work.heap.size(); }

    /**
     * Polling the usual full prefix leaves the exact stock heap on the worker.
     * If an external quota, iteration or insertion stops the drain early,
     * reinserting the suffix would change the next tick among comparator ties.
     * Replay only the consumed polls on a fresh copy of the untouched source.
     * Only this exceptional path needs another heap or does owner-side polling.
     */
    public PriorityQueue<T> release() {
        if (!work.due.isEmpty()) {
            var exact = new PriorityQueue<>(source);
            int consumed = work.prefix - work.due.size();
            for (int i = 0; i < consumed; i++) exact.remove();
            work.heap = exact;
            work.due.clear();
        }
        return work.heap;
    }

    @Override public boolean offer(T t) { return release().offer(t); }
    @Override public Iterator<T> iterator() { return release().iterator(); }
}

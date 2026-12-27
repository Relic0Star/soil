package dev.regionforge.core;

import java.util.*;
import java.util.function.Predicate;

/**
 * A transactional, read-only input to a worker. The worker takes ownership
 * of a private heap, then extracts a due prefix using its original comparator.
 * The level owner consumes that prefix through the normal vanilla API.
 */
public final class PreparedQueue<T> extends AbstractQueue<T> {
    private final PriorityQueue<T> remaining;
    private final ArrayDeque<T> due;
    private boolean computed;

    public PreparedQueue(PriorityQueue<T> source) {
        if (source.getClass() != PriorityQueue.class) throw new IllegalArgumentException("Custom priority queue");
        remaining = new PriorityQueue<>(source);  // preserves exact heap order, including equal keys
        due = new ArrayDeque<>(Math.min(32, source.size()));
    }

    public void prepare(Predicate<? super T> eligible) {
        if (computed) throw new IllegalStateException("One preparation per snapshot");
        computed = true;
        while (!remaining.isEmpty() && eligible.test(remaining.element())) due.addLast(remaining.remove());
    }

    public int prepared() { return due.size(); }
    @Override public T peek() { return due.isEmpty() ? remaining.peek() : due.getFirst(); }
    @Override public T poll() { return due.isEmpty() ? remaining.poll() : due.removeFirst(); }
    @Override public int size() { return due.size() + remaining.size(); }

    /** If another transformer changes the drain budget, retain all leftovers. */
    public PriorityQueue<T> release() {
        while (!due.isEmpty()) remaining.add(due.removeFirst());
        return remaining;
    }
    @Override public boolean offer(T t) { return release().offer(t); }
    @Override public Iterator<T> iterator() { return release().iterator(); }
}

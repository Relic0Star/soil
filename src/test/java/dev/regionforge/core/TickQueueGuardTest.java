package dev.regionforge.core;

import java.util.*;

/** No Minecraft bootstrap required. A policy check must not enter a modded queue. */
public final class TickQueueGuardTest {
    private int checks;

    private void check(boolean accepted, String message) {
        checks++;
        if (!accepted) throw new AssertionError(message);
    }

    private static final class ModContainers extends PriorityQueue<Integer> {
        ModContainers(Comparator<Integer> order) { super(order); }
        @Override public int size() { throw new AssertionError("extra container size query"); }
        @Override public Iterator<Integer> iterator() { throw new AssertionError("custom queue iteration"); }
        @Override public Comparator<? super Integer> comparator() { throw new AssertionError("custom comparator query"); }
    }

    private static final class ModCallbacks extends ArrayDeque<Integer> {
        @Override public int size() { throw new AssertionError("extra callback size query"); }
        @Override public Iterator<Integer> iterator() { throw new AssertionError("custom callback iteration"); }
    }

    public int run() {
        Comparator<Integer> order = Integer::compare;
        var nativeContainers = new PriorityQueue<>(order);
        nativeContainers.addAll(List.of(4, 1, 2));
        var nativeCallbacks = new ArrayDeque<>(List.of(9, 8));
        check(PreparedQueue.supportsTickQueues(nativeContainers, order, nativeCallbacks), "native queues rejected");
        check(!PreparedQueue.supportsTickQueues(new ModContainers(order), order, nativeCallbacks), "container subclass");
        check(!PreparedQueue.supportsTickQueues(nativeContainers, order, new ModCallbacks()), "callback subclass");
        check(!PreparedQueue.supportsTickQueues(new LinkedList<>(), order, nativeCallbacks), "replacement container");
        check(!PreparedQueue.supportsTickQueues(nativeContainers, order, new LinkedList<>()), "replacement callback queue");
        Comparator<Integer> replacement = (left, right) -> { throw new AssertionError("ran comparator"); };
        check(PreparedQueue.stockHeap(nativeContainers, order) == nativeContainers, "lost stock heap identity");
        check(PreparedQueue.stockHeap(new ModContainers(order), order) == null, "entered a modded inner heap");
        check(PreparedQueue.stockHeap(new PriorityQueue<>(replacement), order) == null, "custom inner order");
        check(PreparedQueue.stockHeap(null, order) == null, "absent inner heap");
        check(PreparedQueue.stockHeap(new PriorityQueue<Integer>(), null) == null, "null order matched");
        check(!PreparedQueue.supportsTickQueues(new PriorityQueue<>(replacement), order, nativeCallbacks), "custom order");
        check(!PreparedQueue.supportsTickQueues(new PriorityQueue<Integer>(), null, nativeCallbacks), "unknown order");
        check(!PreparedQueue.supportsTickQueues(null, order, nativeCallbacks), "missing containers");
        check(!PreparedQueue.supportsTickQueues(nativeContainers, order, null), "missing callbacks");
        check(nativeContainers.size() == 3 && nativeContainers.poll() == 1 && nativeContainers.poll() == 2
                && nativeContainers.poll() == 4, "native heap was modified");
        check(List.copyOf(nativeCallbacks).equals(List.of(9, 8)), "native callback order was modified");
        return checks;
    }

    public static void main(String[] args) {
        System.out.println("PASS " + new TickQueueGuardTest().run() + " tick queue compatibility checks");
    }
}

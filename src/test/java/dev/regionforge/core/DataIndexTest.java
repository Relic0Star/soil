package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;

final class DataIndexTest {
    private static final class Entry { int value; }
    private int assertions;
    private void check(boolean ok) {
        if (!ok) throw new AssertionError("entity data index diverged from its owner");
        assertions++;
    }
    int run() throws Exception {
        var lock = new ReentrantReadWriteLock();
        var a = new DataIndex<Entry>(lock);
        var b = new DataIndex<Entry>(lock);
        for (int id = -1; id <= 255; id++) {
            var entry = new Entry();
            check(a.lookup(id) == null && b.lookup(id) == null && !a.remember(id, null));
            check(a.remember(id, entry) == (id >= 0 && id < 32));
            if (id < 0 || id >= 32) { check(a.lookup(id) == null); continue; }
            check(!a.remember(id, new Entry()) && a.lookup(id) == entry && b.lookup(id) == null);
            entry.value = id + 17;
            check(a.lookup(id).value == id + 17);
        }
        var pool = Executors.newFixedThreadPool(4);
        try {
            var start = new CountDownLatch(1);
            var pending = new ArrayList<Future<Entry>>();
            for (int i=0; i<4; i++) pending.add(pool.submit(() -> {
                start.await();
                for (int k=0; k<2048; k++) b.remember(7,new Entry());
                return b.lookup(7);
            }));
            start.countDown();
            for (var f : pending) check(f.get(5,TimeUnit.SECONDS) == b.lookup(7));
            Entry live = a.lookup(7);
            lock.writeLock().lock();
            try {
                check(a.lookup(7) == null);
                check(pool.submit(() -> a.lookup(7)).get(5,TimeUnit.SECONDS) == null);
                live.value = 12345;
            } finally { lock.writeLock().unlock(); }
            check(pool.submit(() -> a.lookup(7).value).get(5,TimeUnit.SECONDS) == 12345);
            check(a.lookup(7) == live && b.lookup(7) != live);
        } finally { pool.shutdownNow(); }
        return assertions;
    }
}

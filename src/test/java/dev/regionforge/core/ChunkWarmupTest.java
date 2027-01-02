package dev.regionforge.core;

import java.util.*;

final class ChunkWarmupTest {
    private int checks;
    private void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }
    private final class Driver implements ChunkWarmup.Driver<Integer> {
        final Set<Integer> tickets = new LinkedHashSet<>(), loaded = new HashSet<>(), gone = new HashSet<>();
        final List<Integer> starts = new ArrayList<>(), stops = new ArrayList<>();
        int errors;
        @Override public boolean valid(Integer key) { return !gone.contains(key); }
        @Override public void acquire(Integer key) {
            check(tickets.add(key), "no duplicate native ticket");
            starts.add(key);
            if (key == 71) throw new IllegalStateException("partial acquire");
        }
        @Override public boolean ready(Integer key) {
            check(tickets.contains(key), "no reads before ticket");
            if (key == 72) throw new IllegalStateException("probe");
            return loaded.contains(key);
        }
        @Override public void release(Integer key) {
            check(tickets.remove(key), "one release per ticket");
            stops.add(key);
            if (key == 73) throw new IllegalStateException("release");
        }
        @Override public void failure(Integer key, RuntimeException error) { errors++; }
    }
    private void pacing() {
        var driver = new Driver();
        var q = new ChunkWarmup<>(driver);
        for (int i = 0; i < ChunkWarmup.LIMIT; i++)
            check(q.add(i) == ChunkWarmup.Result.QUEUED, "accept up to limit");
        check(driver.tickets.isEmpty(), "commands do not load chunks");
        check(q.add(0) == ChunkWarmup.Result.DUPLICATE, "coalesce even at capacity");
        check(q.add(24) == ChunkWarmup.Result.FULL, "reject overflow");
        q.tick();
        check(driver.starts.equals(List.of(0)), "one at a time");
        for (int t = 1; t < ChunkWarmup.INTERVAL; t++) q.tick();
        check(driver.starts.size() == 1, "admission interval");
        q.tick();
        check(driver.starts.equals(List.of(0,1)), "FIFO second admission");
        for (int t = 0; t < 32; t++) q.tick();
        check(driver.starts.size() == 2 && q.snapshot().loading() == 2, "bound incomplete loads");
        driver.loaded.add(0);
        q.tick();
        check(driver.starts.equals(List.of(0,1,2)) && q.snapshot().ready() == 1, "refill when ready");
        for (int i = 1; i < ChunkWarmup.LIMIT; i++) driver.loaded.add(i);
        for (int t = 0; t < 150; t++) q.tick();
        check(q.snapshot().ready() == ChunkWarmup.LIMIT && q.snapshot().waiting() == 0, "all prepared");
        check(q.isReady(0) && !q.isReady(-1), "readiness by exact key");
        check(q.clear() == ChunkWarmup.LIMIT && q.clear() == 0, "do not extend a pending release");
        check(!q.isReady(0), "check becomes false immediately on clear");
        check(q.snapshot().ready() == 0 && q.snapshot().draining() == ChunkWarmup.LIMIT, "released positions are not ready");
        for (int t = 1; t < ChunkWarmup.GRACE; t++) q.tick();
        check(driver.stops.isEmpty(), "keep tickets through player handover");
        for (int i = 1; i <= ChunkWarmup.LIMIT; i++) {
            q.tick();
            check(driver.stops.size() == i, "stagger normal release");
        }
        check(driver.tickets.isEmpty() && driver.starts.equals(driver.stops), "balanced tickets in order");
        check(q.snapshot().released() == ChunkWarmup.LIMIT, "observed release count");
    }
    private void cleanup() {
        var driver = new Driver();
        var q = new ChunkWarmup<>(driver);
        q.add(1); q.add(2); q.tick();
        check(q.clear() == 2 && q.snapshot().waiting() == 0, "drop waiting, retire in flight");
        check(q.add(1) == ChunkWarmup.Result.DUPLICATE, "no overlap with retiring ticket");
        q.reset();
        check(driver.tickets.isEmpty() && driver.starts.equals(List.of(1)), "mode off releases before next tick");
        q.add(3); q.tick();
        check(driver.tickets.equals(Set.of(3)), "can use again after mode reset");
        driver.gone.add(3);
        q.tick();
        check(driver.tickets.isEmpty() && q.snapshot().failed() == 1, "missing dimension retired");
        driver.gone.add(4);
        q.add(4);
        for (int i = 0; i < 10; i++) q.tick();
        check(!driver.starts.contains(4) && q.snapshot().failed() == 2, "validate before install");
        q.add(5); q.add(6); q.tick();
        q.close(); q.close(); q.tick();
        check(driver.tickets.isEmpty() && !driver.starts.contains(6), "stop does not launch queued work");
        check(q.add(7) == ChunkWarmup.Result.CLOSED, "no restart after close");
    }
    private void expiration() {
        var driver = new Driver();
        var q = new ChunkWarmup<>(driver);
        q.add(10); q.tick();
        for (int i = 0; i < ChunkWarmup.LOAD_TIMEOUT - 1; i++) q.tick();
        check(driver.tickets.size() == 1, "still loading before timeout");
        q.tick();
        check(driver.tickets.isEmpty() && q.snapshot().timedOut() == 1, "unavailable chunk times out");
        driver.loaded.add(11);
        q.add(11); q.tick(); q.tick();
        check(q.snapshot().ready() == 1, "readiness confirmed after acquire");
        for (int i = 0; i < ChunkWarmup.RETENTION - 1; i++) q.tick();
        check(q.snapshot().ready() == 1, "hold until documented limit");
        q.tick();
        check(driver.tickets.isEmpty() && q.snapshot().expired() == 1, "automatic release even without clear");
        q.add(12); driver.loaded.add(12);
        for (int i = 0; i < 8; i++) q.tick();
        check(q.snapshot().ready() == 1, "ready target");
        driver.loaded.remove(12);
        q.tick();
        check(q.snapshot().ready() == 0 && q.snapshot().failed() == 1, "never advertise vanished chunk");
    }
    private void driverFailures() {
        var driver = new Driver();
        var q = new ChunkWarmup<>(driver);
        for (int key : List.of(71,72,73,74)) q.add(key);
        driver.loaded.addAll(List.of(73,74));
        for (int i = 0; i < 40; i++) q.tick();
        check(q.snapshot().ready() == 2 && q.snapshot().failed() == 2, "failures isolated");
        q.reset();
        check(driver.errors == 3 && driver.tickets.isEmpty(), "compensate partial add, continue after bad release");
        check(q.snapshot().releaseErrors() == 1 && q.snapshot().released() == 3, "separate native release errors");
        check(driver.starts.equals(driver.stops), "attempt removal for every native add");
    }
    int run() {
        pacing();
        cleanup();
        expiration();
        driverFailures();
        return checks;
    }
}

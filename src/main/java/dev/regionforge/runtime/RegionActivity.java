package dev.regionforge.runtime;

import java.util.*;

/** Bounded diagnostic history. Keys and snapshots never retain levels, chunks or entities. */
final class RegionActivity {
    private static final int LIMIT = 256;
    private record Key(String dimension, String phase, int cellSize, int x, int z) {}
    private static final class Sample {
        long runs, jobs, last, worst, time;
        String thread;
    }
    private final LinkedHashMap<Key,Sample> recent = new LinkedHashMap<>(64,.75f,true);

    synchronized void record(String dimension, String phase, int cellSize, int x, int z, int jobs, long nanos) {
        Key key = new Key(dimension, phase, cellSize, x, z);
        var sample = recent.computeIfAbsent(key, k -> new Sample());
        sample.runs++;
        sample.jobs += jobs;
        sample.last = nanos;
        sample.worst = Math.max(sample.worst,nanos);
        sample.time = System.nanoTime();
        sample.thread = Thread.currentThread().getName();
        if (recent.size() > LIMIT) recent.remove(recent.keySet().iterator().next());
    }

    synchronized List<String> lines(int limit) {
        var results = new ArrayList<String>();
        var keys = new ArrayList<>(recent.keySet());
        Collections.reverse(keys);
        long now = System.nanoTime();
        // Avoid calling get on the access-ordered map while iterating it.
        Map<Key, Sample> snapshot = new HashMap<>(recent);
        for (Key key : keys) {
            Sample sample = snapshot.get(key);
            if (now - sample.time > 60_000_000_000L) continue;
            results.add(String.format(Locale.ROOT,
                    "%s %s root=[%d,%d] cellChunks=%d runs=%d jobs=%d lastMS=%.3f maxMS=%.3f worker=%s",
                    key.dimension, key.phase, key.x, key.z, key.cellSize, sample.runs, sample.jobs,
                    sample.last / 1e6, sample.worst / 1e6, sample.thread));
            if (results.size() == limit) break;
        }
        return results;
    }
}

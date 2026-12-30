import fr.xephi.authme.data.auth.PlayerAuth;
import fr.xephi.authme.datasource.CacheDataSource;
import fr.xephi.authme.datasource.DataSource;
import java.lang.reflect.Proxy;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Exercise the original AuthMe CacheDataSource against synthetic in-memory rows.
 * No plugin startup, data files, credentials or login code are involved. The
 * gate selects one possible ordering. Its frequency in production is unknown.
 */
public final class CacheProof {
    private static void require(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        require(Runtime.version().feature() == 17, "Use a Java 17 JDK");
        final int n = 12;
        final Thread caller = Thread.currentThread();
        final var data = new ConcurrentHashMap<String, PlayerAuth>();
        final var started = new Semaphore(0);
        final var finish = new Semaphore(0);
        final var reloads = new AtomicInteger();
        final var refreshFaults = new AtomicInteger();
        DataSource memory = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (obj, method, argv) -> {
            if (method.getName().equals("saveAuth")) {
                var row = (PlayerAuth) argv[0];
                return data.putIfAbsent(row.getNickname(), row) == null;
            }
            if (method.getName().equals("getAuth")) {
                String id = (String) argv[0];
                // Block only the cache worker. A direct read on the caller
                // must already see the row, independently of cache refresh.
                if (Thread.currentThread() != caller) {
                    require(data.containsKey(id), "refresh before store");
                    reloads.incrementAndGet();
                    started.release();
                    if (!finish.tryAcquire(2, TimeUnit.SECONDS)) {
                        refreshFaults.incrementAndGet();
                        throw new AssertionError("refresh timed out");
                    }
                }
                return data.get(id);
            }
            throw new AssertionError("unexpected operation: " + method.getName());
        });
        // The two pinned builds do not need an online player cache to read
        // and insert records. Fail immediately on any other data-source call.
        var cached = new CacheDataSource(memory, null);
        int direct = 0, absent = 0, published = 0;
        for (int i = 0; i < n; ++i) {
            String id = "fixture" + i;
            PlayerAuth row = PlayerAuth.builder().name(id).build();
            require(!cached.isAuthAvailable(id), "expected initial miss");
            require(cached.saveAuth(row), "write failed");
            try {
                require(started.tryAcquire(2, TimeUnit.SECONDS), "no asynchronous refresh");
                if (memory.getAuth(id) == row) direct++;
                if (cached.getAuth(id) == null) absent++;
                require(refreshFaults.get() == 0, "refresh gate expired");
            } finally {
                finish.release();
            }
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (cached.getAuth(id) == null && System.nanoTime() < end) Thread.sleep(1);
            if (cached.getAuth(id) == row) published++;
        }
        require(direct == n && absent == n && published == n, "visibility mismatch");
        require(reloads.get() == n && refreshFaults.get() == 0, "worker count");
        System.out.printf("PASS records=%d directVisible=%d pendingCacheMiss=%d afterRefreshVisible=%d reloads=%d refreshTimeouts=%d%n",
                n, direct, absent, published, reloads.get(), refreshFaults.get());
    }
}

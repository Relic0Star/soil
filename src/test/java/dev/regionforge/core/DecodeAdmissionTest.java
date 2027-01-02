package dev.regionforge.core;

import java.io.ByteArrayInputStream;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static java.util.concurrent.TimeUnit.SECONDS;

final class DecodeAdmissionTest {
    private int checks;

    static int run() throws Exception {
        var test = new DecodeAdmissionTest();
        test.expand(2);
        test.expand(3);
        return test.checks;
    }

    private void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
        checks++;
    }

    private static void await(CountDownLatch gate) {
        try {
            if (!gate.await(8, SECONDS)) throw new AssertionError("decoder gate timed out");
        } catch (InterruptedException e) { throw new AssertionError(e); }
    }

    private CompletableFuture<Thread> hold(DecodePool pool, CountDownLatch release, AtomicInteger prepared) {
        var owner = Thread.currentThread();
        var entered = new CountDownLatch(1);
        var reply = pool.submit(() -> {
            entered.countDown();
            if (Thread.currentThread() != owner) await(release);
            return Thread.currentThread();
        }, t -> prepared.incrementAndGet());
        await(entered);
        check(!reply.isDone(), "independent decoder slot lost");
        return reply;
    }

    private void expand(int width) throws Exception {
        var retiring = ConcurrentHashMap.<Thread>newKeySet();
        var marker = new AssertionError("decoder publication");
        var wrong = new AtomicBoolean();
        var fail = new CountDownLatch(1);
        var dead = new CountDownLatch(width - 1);
        var release = new CountDownLatch(1);
        var group = new ThreadGroup("decode-admission") {
            @Override public void uncaughtException(Thread t, Throwable failure) {
                if (!retiring.remove(t) || failure != marker) wrong.set(true);
                dead.countDown();
            }
        };
        var notifications = new AtomicInteger();
        var prepared = new AtomicInteger();
        var input = new ByteArrayInputStream(new byte[]{7}) {
            int closes;
            @Override public void close() { closes++; }
        };
        var pool = new DecodePool(width, group, publish -> {
            notifications.incrementAndGet();
            publish.run();
            if (retiring.contains(Thread.currentThread())) { await(fail); throw marker; }
        });
        var field = DecodePool.class.getDeclaredField("workers");
        field.setAccessible(true);
        var workers = (ThreadPoolExecutor) field.get(pool);
        var factory = workers.getThreadFactory();
        var denied = new AtomicInteger();
        workers.setThreadFactory(job -> {
            // Consume the real replacement marker, then refuse only the dying worker's launch.
            var thread = factory.newThread(job);
            if (!retiring.contains(Thread.currentThread())) return thread;
            denied.incrementAndGet();
            return null;
        });
        var held = new ArrayList<CompletableFuture<Thread>>();
        var delegated = new FutureTask<>(() -> {
            if (width == 3) held.add(hold(pool, release, prepared));
            var reply = pool.submit(() -> {
                try (input) {
                    if (input.read() != 7) throw new AssertionError("decoder replayed input");
                    return Thread.currentThread();
                }
            }, t -> prepared.incrementAndGet());
            return workers.getQueue().isEmpty() && reply.getNow(null) == Thread.currentThread();
        });
        var mailbox = new Thread(null, delegated, "other-mailbox", 0L, false);
        mailbox.setDaemon(true);
        var hook = new InheritableThreadLocal<Boolean>() {
            @Override protected Boolean childValue(Boolean value) {
                mailbox.start();
                try { mailbox.join(5000); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                if (mailbox.isAlive()) throw new AssertionError("delegated submission blocked");
                return value;
            }
        };
        try (pool) {
            try {
                for (int i = 1; i < width; i++)
                    check(pool.submit(() -> retiring.add(Thread.currentThread())).get(5, SECONDS), "worker reused");
                held.add(hold(pool, release, prepared));
                fail.countDown();
                await(dead);
                check(!wrong.get() && retiring.isEmpty() && denied.get() == width - 1
                        && workers.getPoolSize() == 1, "wrong failure or replacement");
                hook.set(true);
                try { held.add(hold(pool, release, prepared)); }
                finally { hook.remove(); }
                check(delegated.isDone() && delegated.get(), "delegated read queued during expansion");
                var warm = pool.submit(Thread::currentThread, t -> prepared.incrementAndGet());
                check(!warm.isDone() && workers.getQueue().size() == 1, "warm queue unavailable");
                release.countDown();
                var readers = new HashSet<Thread>();
                for (var reply : held) readers.add(reply.get(5, SECONDS));
                check(readers.size() == width && readers.contains(warm.get(5, SECONDS)), "worker reuse");
            } finally {
                fail.countDown();
                release.countDown();
            }
        }
        check(workers.isTerminated() && workers.getQueue().isEmpty() && !wrong.get()
                && input.closes == 1 && prepared.get() == width + 1 && notifications.get() == 2 * width,
                "decoder drain, preparation or publication count");
    }
}

package dev.regionforge.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

final class LoginPacerTest {
    private int checks;
    private void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
        checks++;
    }
    private void config() {
        var properties = new Properties();
        check(Settings.parse(properties, 6).loginBudget() == 0, "default leaves normal negotiation alone");
        check(Settings.disabled().loginBudget() == 0, "disabled policy");
        for (int i = 0; i <= 16; i++) {
            properties.setProperty("login-approvals-per-tick", Integer.toString(i));
            var gate = new LoginPacer(Settings.parse(properties, 6).loginBudget());
            check(gate.enabled() == (i > 0), "enabled");
            check(gate.snapshot().capacity() == Math.min(128, 40 * i), "bounded waiting slots");
        }
        for (String value : List.of("-1", "17", "not-a-number", "99999999999")) {
            properties.setProperty("login-approvals-per-tick", value);
            try { Settings.parse(properties, 6); throw new AssertionError("bad budget"); }
            catch (IllegalArgumentException expected) { check(expected.getMessage().contains("login-approvals"), "key"); }
        }
        var off = new LoginPacer(0);
        check(off.defer(() -> true) == null && off.snapshot().queued() == 0, "no future when disabled");
    }

    private void fifoAndLifecycle() {
        var gate = new LoginPacer(2);
        var order = new ArrayList<Integer>();
        var all = new ArrayList<CompletableFuture<Void>>();
        for (int i = 0; i < 80; i++) {
            int id = i;
            var item = gate.defer(() -> id != 0);
            item.thenRun(() -> order.add(id));
            all.add(item);
        }
        check(gate.defer(() -> true) == null && gate.snapshot().overflow() == 1, "full queue");
        check(gate.snapshot().peak() == 80, "peak");
        check(all.get(1).cancel(false), "cancel");
        gate.tick();
        check(order.equals(List.of(0, 2, 3)), "retire departed connections and deliver in order");
        check(gate.snapshot().departed() == 2 && gate.snapshot().released() == 2, "lost connections do not use a slot");
        check(gate.snapshot().pending() == 76, "only two live completions");
        var provider = new CompletableFuture<Void>();
        var combined = CompletableFuture.allOf(provider, all.get(4));
        gate.tick();
        check(all.get(4).isDone() && !combined.isDone(), "does not hurry another handler");
        provider.completeExceptionally(new IllegalStateException("denied"));
        check(combined.isCompletedExceptionally(), "does not swallow another handler's failure");
        gate.close();
        gate.close();
        check(gate.defer(() -> true) == null && all.stream().allMatch(CompletableFuture::isDone), "no leaked tasks");
        check(gate.snapshot().pending() == 0 && gate.snapshot().stopped() == 74, "shutdown drains once");
        check(order.size() == 79 && order.get(78) == 79, "no lost or double completions");
    }

    private void callback() {
        var gate = new LoginPacer(2);
        var posted = new AtomicReference<CompletableFuture<Void>>();
        var first = gate.defer(() -> true);
        first.thenRun(() -> posted.set(gate.defer(() -> true)));
        gate.tick();
        check(first.isDone() && !posted.get().isDone(), "callback cannot consume this tick's spare slot");
        var bad = gate.defer(() -> { throw new IllegalStateException("gone"); });
        var failedLink = gate.defer(() -> { throw new NoClassDefFoundError("provider"); });
        var last = gate.defer(() -> true);
        gate.tick();
        check(posted.get().isDone() && bad.isDone() && !failedLink.isDone(), "failed probe is isolated and charged");
        gate.tick();
        check(failedLink.isDone() && last.isDone(), "other logins keep advancing");
        check(gate.snapshot().errors() == 2 && gate.snapshot().released() == 3, "probe failure accounting");
        gate.close();
    }

    private void producers() throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        var owner = Thread.currentThread();
        try {
            for (int round = 0; round < 32; round++) {
                var gate = new LoginPacer(4);
                var barrier = new CyclicBarrier(8);
                List<Future<List<CompletableFuture<Void>>>> batches = new ArrayList<>();
                for (int i = 0; i < 8; i++) batches.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    var list = new ArrayList<CompletableFuture<Void>>();
                    for (int j = 0; j < 16; j++) list.add(gate.defer(() -> {
                        if (Thread.currentThread() != owner) throw new AssertionError("connection inspected on producer");
                        return true;
                    }));
                    return list;
                }));
                List<List<CompletableFuture<Void>>> data = new ArrayList<>();
                for (var batch : batches) data.add(batch.get(10, TimeUnit.SECONDS));
                check(gate.snapshot().pending() == 128, "all concurrent producers");
                for (int tick = 1; tick <= 32; tick++) {
                    gate.tick();
                    check(gate.snapshot().released() == 4L * tick, "owner budget");
                    for (var list : data) {
                        boolean blocked = false;
                        for (var item : list) {
                            if (!item.isDone()) blocked = true;
                            else if (blocked) throw new AssertionError("producer order");
                        }
                    }
                }
                gate.close();
                check(gate.snapshot().pending() == 0 && gate.snapshot().stopped() == 0, "all completed");
            }
        } finally {
            pool.shutdownNow();
            check(pool.awaitTermination(10, TimeUnit.SECONDS), "workers stopped");
        }
    }

    int run() throws Exception {
        config();
        fifoAndLifecycle();
        callback();
        producers();
        return checks;
    }
    public static void main(String[] args) throws Exception {
        System.out.println("PASS " + new LoginPacerTest().run() + " login queue checks");
    }
}

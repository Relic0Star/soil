package dev.regionforge.core;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import static dev.regionforge.core.Compatibility.Feature.*;
import static dev.regionforge.core.OperationAudit.Route.*;

final class OperationAuditTest {
    private int checks;

    private void check(boolean test) {
        checks++;
        if (!test) throw new AssertionError("operation audit #" + checks);
    }

    int run() throws Exception {
        var audit = new OperationAudit();
        check(audit.current() == null && audit.snapshot().rows().isEmpty());
        audit.start();
        var window = audit.current();
        window.record(HOPPERS, "move", OWNER, "forge-inventory", "minecraft:hopper");
        window.record(HOPPERS, "move", OWNER, "forge-inventory", "minecraft:hopper");
        window.record(MACHINES, "tick", REGION, "cooldown", "minecraft:hopper");
        window.handoff(ENTITIES, HandoffOperation.JUMP_FACTOR, "example:jump_pad", 91, true);
        window.handoff(ENTITIES, HandoffOperation.JUMP_FACTOR, "example:jump_pad", 52, false);
        var view = audit.snapshot();
        check(view.recording() && view.rows().size() == 3 && view.dropped() == 0);
        var first = view.rows().get(0);
        check(first.key().feature() == ENTITIES && first.key().route() == HANDOFF);
        check(first.key().subject().equals("example:jump_pad"));
        check(first.count() == 2 && first.failures() == 1 && first.nanos() == 143);
        check(view.rows().get(2).count() == 2);
        audit.stop();
        var stopped = audit.snapshot();
        check(!stopped.recording() && stopped.rows().equals(view.rows()));
        window.record(HOPPERS, "move", OWNER, "forge-inventory", "minecraft:hopper");
        audit.stop();
        check(audit.snapshot().equals(stopped));
        audit.start();
        window.record(HOPPERS, "move", OWNER, "late", "minecraft:hopper");
        check(audit.snapshot().rows().isEmpty());
        var shared = audit.current();
        var threads = new ArrayList<Thread>();
        var go = new CountDownLatch(1);
        for (int i=0; i<8; i++) {
            int worker = i;
            var thread = new Thread(() -> {
                try { go.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
                for (int j=0; j<10000; j++) {
                    shared.record(MACHINES,"tick",OWNER,"guard","example:machine");
                    shared.record(ENTITIES,"tick",REGION,"eligible","example:e"+worker+"_"+j);
                }
            });
            threads.add(thread);
            thread.start();
        }
        go.countDown();
        for (var thread : threads) thread.join();
        audit.stop();
        var full = audit.snapshot();
        check(full.rows().size() == OperationAudit.MAX_KEYS);
        check(full.rows().stream().mapToLong(OperationAudit.Row::count).sum() + full.dropped() == 160000);
        check(full.rows().stream().anyMatch(r -> r.key().subject().equals("example:machine") && r.count()==80000));
        audit.clear();
        check(audit.current() == null && audit.snapshot().rows().isEmpty());
        audit.start();
        audit.current().record(RANDOM, "crop", REGION, "eligible", "");
        audit.clear();
        check(audit.current() != null && audit.snapshot().rows().isEmpty());
        System.out.println("PASS operation audit, aggregation, freeze, generation isolation and bounded concurrent capture");
        return checks;
    }
}

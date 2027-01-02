package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.regionforge.core.HandoffOperation.*;

/** Exercise real gates, not simulated thread names or a separate test lock. */
final class HandoffTraceTest {
    private final AtomicInteger checks = new AtomicInteger();

    private void check(boolean condition) {
        checks.incrementAndGet();
        if (!condition) throw new AssertionError("Handoff trace invariant");
    }

    int run() throws Exception {
        for (boolean batch : List.of(true,false)) simultaneous(batch);
        generations();
        sharedHistory();
        return checks.get();
    }

    private void simultaneous(boolean batch) {
        Thread owner = Thread.currentThread();
        var trace = new HandoffTrace();
        check(trace.lane("world","entities",8,0,0) == null);
        check(!trace.snapshot().recording() && trace.snapshot().events().isEmpty());
        trace.start(4);
        for (int invalid : new int[]{0, -1, HandoffTrace.MAX_CAPACITY+1}) {
            try { trace.start(invalid); throw new AssertionError("bad capacity accepted"); }
            catch (IllegalArgumentException expected) { check(trace.snapshot().capacity()==4); }
        }

        var gate = new OwnerGate(batch);
        var ready = new CountDownLatch(4);
        var calls = new AtomicInteger();
        var threads = new ConcurrentHashMap<Integer, Long>();
        try (var pool = new BarrierPool("trace",4,owner.getThreadGroup())) {
            gate.run(pool,List.of(0,1,2,3),i -> {
                var lane = trace.lane("world","entities",8,-i,7);
                var lease = new ReadLease<Integer>(gate,true);
                try { lane.call(lease,OTHER,() -> 0); throw new AssertionError("invalid lease"); }
                catch (IllegalStateException expected) { /* Not a handoff. */ }
                lease.read(i,unused -> {
                    threads.put(i,Thread.currentThread().getId());
                    lease.remember(3,i);
                    ready.countDown();
                    try { check(ready.await(5,TimeUnit.SECONDS)); }
                    catch (InterruptedException ex) { throw new AssertionError(ex); }
                    var marker = new AssertionError("owner error");
                    Thread.currentThread().interrupt();
                    try {
                        int result = lane.call(lease, i==1 ? ENTITY_FRICTION : EQUIPMENT, () -> {
                            check(Thread.currentThread()==owner);
                            calls.incrementAndGet();
                            if (i==1) throw marker;
                            return i+10;
                        });
                        check(i!=1 && result==i+10);
                    } catch (AssertionError error) { check(i==1 && error==marker); }
                    check(Thread.interrupted());
                    check(lease.lookup(3)==null);
                });
            }, i -> { throw new AssertionError("unexpected inline"); });
        }
        check(calls.get()==4 && gate.handoffs()==4 && gate.rounds()==1 && gate.peakBatch()==4);
        trace.stop();
        var view = trace.snapshot();
        check(!view.recording() && view.total()==4 && view.overwritten()==0 && view.unavailable()==0);
        var seen = new HashSet<Integer>();
        for (var e : view.events()) {
            int i = -e.region().rootX();
            check(seen.add(i) && e.sourceId()==threads.get(i) && e.sourceThread().startsWith("trace"));
            check(e.targetId()==owner.getId() && e.targetThread().equals(owner.getName()));
            check(e.region().equals(new HandoffTrace.Region("world","entities",8,-i,7)));
            check(e.operation()==(i==1 ? ENTITY_FRICTION : EQUIPMENT) && e.success()==(i!=1));
            check(e.timestampMs()>0 && e.queueNanos()>=0 && e.executionNanos()>=0);
            check(e.totalNanos()>=e.queueNanos()+e.executionNanos());
            check(e.resumeNanos()>=0 && e.queueNanos()+e.executionNanos()+e.resumeNanos()==e.totalNanos());
        }
        check(seen.size()==4);
        try { view.events().clear(); throw new AssertionError("mutable snapshot"); }
        catch (UnsupportedOperationException expected) { check(trace.snapshot().equals(view)); }
    }

    private void generations() {
        var trace = new HandoffTrace();
        var gate = new OwnerGate();
        trace.start(1);
        try (var pool = new BarrierPool("trace",2,Thread.currentThread().getThreadGroup())) {
            gate.run(pool,List.of(0,1),i -> {
                if (i!=0) return;
                var lane = trace.lane("world","water",4,-1,-1);
                var lease = new ReadLease<>(gate,false);
                lease.read(i,ignored -> {
                    try { lane.call(lease, OTHER, null); throw new AssertionError("null callback accepted"); }
                    catch (NullPointerException expected) { check(trace.snapshot().total()==0); }
                    lane.call(lease, WATER_SPREAD, () -> { trace.clear(); return null; });
                    check(trace.snapshot().recording() && trace.snapshot().total()==0);
                    lane.call(lease, WATER_SCHEDULE, () -> { trace.start(1); return null; });
                    check(trace.snapshot().total()==0);
                    lane.call(lease, WATER_NEIGHBORS, () -> null);
                    var failure = new IllegalArgumentException("expected");
                    try {
                        lane.call(lease, BLOCK_SET, () -> { throw failure; });
                        throw new AssertionError("owner failure swallowed");
                    }
                    catch (IllegalArgumentException ex) { check(ex==failure); }
                    lane.call(lease, CHUNK_LOOKUP, () -> { trace.stop(); return null; });
                    check(lane.call(lease, OTHER, () -> 78)==78);
                });
            }, i -> { throw new AssertionError("unexpected inline"); });
        }
        check(gate.handoffs()==6);
        trace.stop();
        var view = trace.snapshot();
        check(view.total()==2 && view.overwritten()==1 && view.unavailable()==0);
        var event = view.events().get(0);
        check(event.sequence()==2 && event.operation()==BLOCK_SET && !event.success());
        trace.clear();
        check(trace.snapshot().events().isEmpty() && !trace.snapshot().recording());
        check(view.events().size()==1 && view.events().get(0)==event);
    }

    private void sharedHistory() throws Exception {
        var trace = new HandoffTrace();
        var owners = Executors.newFixedThreadPool(2);
        try (var pool = new BarrierPool("trace",4,Thread.currentThread().getThreadGroup())) {
            for (int capacity : new int[]{1, 17, HandoffTrace.MAX_CAPACITY}) {
                trace.start(capacity);
                var done = new ArrayList<Future<?>>();
                for (String world : List.of("a","b")) done.add(owners.submit(() -> {
                    var gate = new OwnerGate();
                    gate.run(pool,List.of(0,1),i -> {
                        var lane = trace.lane(world,"gravity",4,i,-i);
                        var lease = new ReadLease<>(gate,false);
                        lease.read(i,n -> {
                            for (int j=0; j<300; j++) {
                                check(lane.call(lease,FALLING_SPAWN,gate::onOwner));
                                if (j%50==0) ordered(trace.snapshot());
                            }
                        });
                    },i -> { throw new AssertionError("unexpected inline"); });
                    check(gate.handoffs()==600);
                }));
                for (var task : done) task.get(15,TimeUnit.SECONDS);
                trace.stop();
                var view = trace.snapshot();
                check(view.total()==1200 && view.overwritten()==1200-capacity);
                check(view.unavailable()==0 && view.events().size()==capacity);
                ordered(view);
            }
        } finally { owners.shutdownNow(); }
    }

    private void ordered(HandoffTrace.Snapshot view) {
        long last = view.total()+1;
        boolean valid = true;
        for (var event : view.events()) {
            valid &= event.sequence()<last && event.sequence()>view.overwritten();
            valid &= event.sourceId()!=event.targetId() && event.success() && event.operation()==FALLING_SPAWN;
            last = event.sequence();
        }
        // Concurrent readers can see different row counts on each run.
        check(valid && view.unavailable()>=0 && view.events().size()<=view.capacity());
    }
}

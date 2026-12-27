package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** No game classes. Exercise the same gate and cache used by every live lane. */
final class ReadLeaseTest {
    private final AtomicInteger checks = new AtomicInteger();
    private void check(boolean ok) {
        checks.incrementAndGet();
        if (!ok) throw new AssertionError("Read lease invariant");
    }
    private void outside(Runnable work) {
        try { work.run(); }
        catch (IllegalStateException expected) { check(true); return; }
        throw new AssertionError("Operation outside the active visitor did not fail");
    }

    // No reader can finish before the other three are inside the lease.
    // Publishing before unlock makes the entire group visible to the owner
    // before it can obtain the write lock.
    private void simultaneous(boolean batched) {
        var owner = Thread.currentThread();
        var gate = new OwnerGate(batched);
        var ready = new CountDownLatch(4);
        int[] took = new int[4];
        var resumed = new AtomicInteger();
        try (var pool = new BarrierPool("publication-test",4,owner.getThreadGroup())) {
            gate.run(pool,List.of(0,1,2,3), lane -> {
                var lease = new ReadLease<Integer>(gate,true);
                var marker = new AssertionError("expected owner failure");
                lease.readAll(List.of(1,2), i -> {
                    check(lease.lookup(0)==null);
                    if (i==2) { resumed.incrementAndGet(); return; }
                    lease.remember(0,i);
                    ready.countDown();
                    try { check(ready.await(5,TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                    Thread.currentThread().interrupt();
                    try {
                        int response = lease.call(() -> {
                            check(Thread.currentThread()==owner && resumed.get()==0);
                            took[lane]++;
                            if (lane==2) throw marker;
                            return lane+10;
                        });
                        check(response==lane+10 && lane!=2);
                    } catch (AssertionError e) { check(e==marker && lane==2); }
                    check(Thread.interrupted());
                    check(lease.lookup(0)==null);
                });
            }, n -> { throw new AssertionError("unexpected inline batch"); });
        }
        check(resumed.get()==4 && Arrays.equals(took,new int[]{1,1,1,1}));
        check(gate.handoffs()==4 && gate.rounds()==1 && gate.peakBatch()==4);
    }

    private void batches() {
        var owner = Thread.currentThread();
        var gate = new OwnerGate();
        var entries = java.util.stream.IntStream.range(0,1025).boxed().toList();
        int[] positions = new int[4];
        var active = new AtomicInteger();
        var ready = new CountDownLatch(4);
        var writes = new AtomicInteger();
        try (var pool = new BarrierPool("burst-test",4,owner.getThreadGroup())) {
            gate.run(pool, List.of(0,1,2,3), lane -> {
                var lease = new ReadLease<Integer>(gate,true);
                lease.readAll(List.of(), n -> { throw new AssertionError("empty visit"); });
                lease.readAll(entries, i -> {
                    check(positions[lane]++ == i);
                    check(lease.lookup(0) == null);
                    active.incrementAndGet();
                    if (i==0) {
                        ready.countDown();
                        try { check(ready.await(5,TimeUnit.SECONDS)); }
                        catch (InterruptedException e) { throw new AssertionError(e); }
                        outside(() -> lease.readAll(entries,k -> {}));
                        outside(() -> lease.read(0,k -> {}));
                    }
                    check(lease.remember(0,i).equals(lease.lookup(0)));
                    active.decrementAndGet();
                    if ((i & 15) == lane) {
                        int old = writes.get();
                        int value = lease.call(() -> {
                            check(Thread.currentThread()==owner && active.get()==0);
                            return writes.incrementAndGet();
                        });
                        check(value>old && lease.lookup(0)==null);
                        lease.remember(0,i);
                    }
                });
                outside(() -> lease.lookup(0));
                int[] visits = {0};
                try {
                    lease.readAll(entries, i -> {
                        visits[0]++;
                        if (i==17) {
                            lease.remember(0,1);
                            lease.call(() -> { throw new ArithmeticException("expected"); });
                        }
                    });
                    throw new AssertionError("batch failure lost");
                } catch (ArithmeticException expected) { check(visits[0]==18); }
                lease.readAll(List.of(0), v -> check(lease.lookup(0)==null));
                outside(() -> lease.remember(0,1));
            }, n -> { throw new AssertionError("unexpected inline batch"); });
        }
        for (int pos : positions) check(pos==1025);
        check(writes.get()==257 && gate.handoffs()==261 && active.get()==0);
        System.out.println("PASS 4,100 ordered visits, per-visitor cache expiry, 261 exclusive handoffs and recovery");
    }

    int run() {
        final Thread owner = Thread.currentThread();
        final OwnerGate gate = new OwnerGate();
        final AtomicInteger changes = new AtomicInteger();
        final CountDownLatch all = new CountDownLatch(4);
        try (var pool = new BarrierPool("cache-test",4,owner.getThreadGroup())) {
            gate.run(pool, List.of(0,1,2,3), lane -> {
                var lease = new ReadLease<Object>(gate,true);
                var disabled = new ReadLease<Object>(gate,false);
                outside(() -> lease.remember(0, new Object()));
                outside(() -> lease.lookup(0));
                outside(() -> lease.call(Object::new));
                final Object[] originals = {new Object(), new Object(), new Object(), new Object()};
                long[] ids = {RegionPlan.pack(0,0),RegionPlan.pack(-1,0),
                        RegionPlan.pack(0,-1),RegionPlan.pack(-1,-1)};
                lease.read(lane, ignored -> {
                    all.countDown();
                    try { check(all.await(10,TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                    outside(() -> lease.read(1, a -> {}));
                    for (int i=0;i<4;i++) {
                        check(lease.lookup(ids[i]) == null);
                        check(lease.remember(ids[i], originals[i]) == originals[i]);
                    }
                    for (int i=0;i<4;i++) check(lease.lookup(ids[i]) == originals[i]);
                    check(lease.lookup(RegionPlan.pack(2,0)) == null);
                    check(lease.lookup(RegionPlan.pack(Integer.MIN_VALUE,0)) == null);
                    check(lease.remember(Long.MIN_VALUE,null) == null);
                    check(lease.lookup(Long.MIN_VALUE) == null);
                    check(lease.hits()==4 && lease.misses()==7);
                    check(lease.call(() -> Thread.currentThread()==owner));
                    for (long key:ids) check(lease.lookup(key) == null);
                    lease.remember(0, originals[0]);
                    try {
                        lease.call(() -> { throw new IllegalStateException("owner failure"); });
                        throw new AssertionError("Exception lost at handoff");
                    } catch (IllegalStateException e) { check("owner failure".equals(e.getMessage())); }
                    check(lease.lookup(0)==null);
                });
                disabled.read(0, ignored -> {
                    disabled.remember(1, originals[1]);
                    check(disabled.lookup(1)==null && disabled.hits()==0 && disabled.misses()==0);
                });
                // Match a reference cache spanning only uninterrupted reads.
                var random = new Random(72203+lane);
                for (int pass=0; pass<50;pass++) {
                    lease.read(pass, round -> {
                        for (long id:ids) check(lease.lookup(id)==null);
                        var expected = new HashMap<Long,Object>();
                        var occupied = new HashMap<Integer,Long>();
                        for (int draw=0;draw<256;draw++) {
                            int x=random.nextInt(16)-8, z=random.nextInt(16)-8;
                            long id=RegionPlan.pack(x,z);
                            long alias=RegionPlan.pack(x+2,z-2);
                            Object prior=expected.get(id);
                            Object value=lease.lookup(id);
                            check(value==prior);
                            int parity = Math.floorMod(x,2) + 2 * Math.floorMod(z,2);
                            Long previous = occupied.put(parity,id);
                            if (previous!=null) expected.remove(previous);
                            Object replacement=new Object();
                            check(lease.remember(id,replacement)==replacement);
                            expected.put(id,replacement);
                            check(lease.lookup(id)==replacement);
                            check(lease.lookup(alias)==null);
                            if (draw%64==63) {
                                int change=lease.call(changes::incrementAndGet);
                                check(change>0);
                                check(lease.lookup(id)==null);
                                expected.clear();
                                occupied.clear();
                            }
                        }
                        lease.remember(0,originals[0]);
                    });
                }
                try {
                    lease.read(lane, v -> { lease.remember(3,originals[3]); throw new ArithmeticException(); });
                    throw new AssertionError("visitor exception swallowed");
                } catch (ArithmeticException expected) { check(true); }
                lease.read(lane, v -> check(lease.lookup(3)==null));
                outside(() -> lease.lookup(0));
            }, lane -> { throw new AssertionError("Unexpected owner lane"); });
        }
        check(changes.get()==800);
        check(gate.handoffs()==808);
        System.out.println("PASS 4 concurrent read leases, 51,200 lookups, 808 handoffs, misses, failures and invalidation");
        batches();
        simultaneous(true);
        simultaneous(false);
        return checks.get();
    }
}

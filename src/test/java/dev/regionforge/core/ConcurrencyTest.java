package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.stream.IntStream;

final class ConcurrencyTest {
    private int assertions;
    private void check(boolean value, String message) {
        assertions++;
        if (!value) throw new AssertionError(message);
    }
    private static void require(boolean value) {
        if (!value) throw new AssertionError("Concurrency invariant violated on " + Thread.currentThread());
    }
    private static void await(CountDownLatch latch) {
        try { require(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException ex) { throw new AssertionError(ex); }
    }

    int run() throws Exception {
        handoffs();
        clocks();
        stopAndReenable();
        grid();
        furnace();
        return assertions;
    }

    private void handoffs() throws Exception {
        var owner = Thread.currentThread();
        var gate = new OwnerGate();
        var lockValue = new int[1];
        var workerThreads = ConcurrentHashMap.<Thread>newKeySet();
        var active = new AtomicInteger();
        var overlap = new AtomicInteger();
        try (var pool = new BarrierPool("gate-test", 4, owner.getThreadGroup())) {
            CountDownLatch ready = new CountDownLatch(4);
            gate.run(pool, IntStream.range(0, 1024).boxed().toList(), i -> gate.read(i, index -> {
                workerThreads.add(Thread.currentThread());
                int now = active.incrementAndGet();
                overlap.accumulateAndGet(now, Math::max);
                if (index < 4) { ready.countDown(); await(ready); }
                active.decrementAndGet();
                int after = gate.call(() -> {
                    require(Thread.currentThread() == owner && active.get() == 0);
                    return ++lockValue[0];
                });
                require(after >= 1);
                if (index % 31 == 0) {
                    try { gate.call(() -> { throw new IllegalStateException("expected"); }); throw new AssertionError(); }
                    catch (IllegalStateException ex) { require(ex.getMessage().equals("expected")); }
                    gate.call(() -> { require(Thread.currentThread() == owner); return true; });
                }
            }), i -> { throw new AssertionError("Unexpected inline worker"); });
            check(workerThreads.size() == 4 && overlap.get() == 4, "reader overlap");
            check(lockValue[0] == 1024 && gate.handoffs() == 1092, "owner calls lost");
            var passed = new AtomicInteger();
            try {
                gate.run(pool, List.of(1,2,3,4), i -> gate.read(i, n -> {
                    if (n == 1) throw new IllegalArgumentException("reader failed");
                    gate.call(() -> passed.incrementAndGet());
                }), i -> { throw new AssertionError(); });
                throw new AssertionError("Expected failure");
            } catch (IllegalArgumentException ex) { check(passed.get() == 3, "exception escaped before join"); }
            // Three concurrent dimension owners sharing one bounded pool.
            var owners = Executors.newFixedThreadPool(3);
            try {
                List<Future<Long>> work = new ArrayList<>();
                for (int i=0; i<3; i++) work.add(owners.submit(() -> {
                    var other = new OwnerGate();
                    var current = Thread.currentThread();
                    for(int round=0;round<40;round++) other.run(pool,List.of(1,2,3,4,5,6), value ->
                            other.read(value, id -> require(other.call(Thread::currentThread) == current)), id -> require(false));
                    return other.handoffs();
                }));
                for (var f : work) check(f.get(10,TimeUnit.SECONDS) == 240, "cross-owner interference");
            } finally { owners.shutdownNow(); }
        }
        System.out.println("PASS real overlap, exclusive owner transfers, nested failures and three dimension coordinators");
    }

    private static RegionMailbox.Work<String> work(String dimension, int x, int z, Runnable calc, BooleanSupplier commit) {
        Thread owner = Thread.currentThread();
        return new RegionMailbox.Work<>() {
            public RegionMailbox.Location<String> capture() {
                require(Thread.currentThread() == owner);
                return dimension == null ? null : new RegionMailbox.Location<>(dimension,x,z);
            }
            public void compute() {
                require(Thread.currentThread() != owner && Thread.currentThread().getName().startsWith("RegionForge-Clock-"));
                calc.run();
            }
            public boolean commit() {
                require(Thread.currentThread() == owner);
                return commit.getAsBoolean();
            }
        };
    }
    private static boolean done(RegionTask task) { return task.result().toCompletableFuture().isDone(); }
    private static Outcome result(RegionTask task) { return task.result().toCompletableFuture().join(); }
    private static void pump(IndependentRegions<String> clocks, BooleanSupplier until) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!until.getAsBoolean()) {
            clocks.drain();
            if (System.nanoTime() > deadline) throw new AssertionError("Clock timeout: " + clocks.status());
            Thread.sleep(2);
        }
    }

    private void clocks() throws Exception {
        var release = new CountDownLatch(1);
        var clocks = new IndependentRegions<String>(3,4,12,12,Thread.currentThread().getThreadGroup());
        try {
            var started = new CountDownLatch(1);
            var slow = clocks.submit(work("overworld",-1,-1, () -> { started.countDown(); await(release); }, () -> true),1);
            clocks.drain();
            await(started);
            var nearCalls = new AtomicInteger();
            var near = clocks.submit(work("overworld",0,0,nearCalls::incrementAndGet,()->true),1);
            var same = clocks.submit(work("overworld",-4,-4,nearCalls::incrementAndGet,()->true),1);
            var other = clocks.submit(work("other",-4,-4,()->{},()->true),1);
            var starts = new CopyOnWriteArrayList<Long>();
            var far = clocks.submit(work("overworld",24,24,()->starts.add(System.nanoTime()),()->true),5);
            var missing = clocks.submit(work(null,1,1,()->require(false),()->false),1);
            var cancelled = clocks.submit(work("overworld",42,42,()->require(false),()->false),1);
            check(cancelled.cancel(), "cancel queued clock");
            var stale = clocks.submit(work("overworld",100,100,()->{},()->false),1);
            var failed = clocks.submit(work("overworld",100,100,()->{throw new IllegalArgumentException("fixture");},()->false),1);
            clocks.drain();
            // No owner ticks whatsoever: a remote clock must finish five steps.
            long stop = System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while (starts.size()<5 && System.nanoTime()<stop) Thread.sleep(3);
            check(starts.size()==5 && !done(far), "independent of owner, commit must wait");
            for(int i=1;i<starts.size();i++) check(starts.get(i)-starts.get(i-1)>40_000_000,"catch-up burst");
            pump(clocks,()->done(far)&&done(other)&&done(stale)&&done(failed));
            check(result(far)==Outcome.COMMITTED && result(other)==Outcome.COMMITTED, "remote clock blocked");
            check(!done(slow)&&!done(near)&&!done(same)&&nearCalls.get()==0,"exclusion violated");
            check(result(missing)==Outcome.UNLOADED && result(stale)==Outcome.STALE && result(cancelled)==Outcome.CANCELLED, "terminal states");
            try { result(failed); throw new AssertionError("failure not delivered"); }
            catch(CompletionException ex){ check(ex.getCause() instanceof IllegalArgumentException,"wrong error"); }
            check(clocks.stats().peak()>=2&&clocks.stats().conflicts()>0&&clocks.views(4).size()<=4,"clock metrics");
            release.countDown();
            pump(clocks,()->clocks.stats().pending()==0);
            check(nearCalls.get()==2&&result(same)==Outcome.COMMITTED&&result(slow)==Outcome.COMMITTED,"queue recovery");
            check(clocks.stats().failed()==1&&clocks.stats().skipped()==3,"outcome counts");
        } finally { release.countDown(); clocks.close(); }
        check(clocks.terminated(),"clock shutdown");
        System.out.println("PASS region clocks advance without owner ticks, adjacent exclusion, error isolation and stale commits");
    }

    private void stopAndReenable() throws Exception {
        var start=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var clocks=new IndependentRegions<String>(2,4,2,1,Thread.currentThread().getThreadGroup());
        try {
            var slow=clocks.submit(work("w",0,0,()->{start.countDown();await(release);},()->{require(false);return true;}),2);
            clocks.drain();
            await(start);
            var cancelled=clocks.submit(work("w",50,50,()->{},()->true),1);
            check(cancelled.cancel(),"cancel pending");
            var rejected=clocks.submit(work("w",40,40,()->{},()->true),1);
            check(result(rejected)==Outcome.OVERLOADED,"capacity excludes in-flight entries");
            clocks.setEnabled(false);
            check(result(slow)==Outcome.STOPPED&&result(cancelled)==Outcome.CANCELLED,"off did not invalidate");
            check(result(clocks.submit(work("w",1,1,()->{},()->true),1))==Outcome.STOPPED,"new work accepted while off");
            clocks.setEnabled(true);
            var next=clocks.submit(work("w",0,0,()->require(release.getCount()==0),()->true),1);
            clocks.drain();
            release.countDown();
            pump(clocks,()->done(next));
            check(result(next)==Outcome.COMMITTED&&clocks.stats().pending()==0,"new epoch lost");
            var held=clocks.submit(work("w",0,0,()->require(false),()->false),1);
            clocks.close();
            check(result(held)==Outcome.STOPPED,"queued task left open");
        } finally { release.countDown(); clocks.close(); }
        System.out.println("PASS off/auto epochs, bounded admission and shutdown with suspended work");
    }

    private void grid() {
        var rng=new Random(2391045);
        for(int k=0;k<300;k++){
            var boxes=new ArrayList<DropGrid.Box>();
            for(int i=0;i<80;i++){
                double x=rng.nextInt(72)*.125-4.5, z=rng.nextInt(72)*.125-4.5, y=rng.nextInt(7)*.125-3;
                boxes.add(new DropGrid.Box(rng.nextInt(3),x,y,z,x+.25,y+.25,z+.25));
            }
            var result=DropGrid.search(new DropGrid.Input(boxes,IntStream.range(0,boxes.size()).boxed().toList()));
            check(!result.fallback(),"unexpected search rejection");
            for(int i=0;i<boxes.size();i++){
                var a=boxes.get(i);
                var naive=new ArrayList<Integer>();
                for(int j=0;j<boxes.size();j++){
                    var b=boxes.get(j);
                    if (i!=j&&a.kind()==b.kind()&&Math.abs(a.x0()-b.x0())<.75&&Math.abs(a.z0()-b.z0())<.75
                            &&Math.abs(a.y0()-b.y0())<.25)naive.add(j);
                }
                check(Arrays.equals(result.neighbours()[i],naive.stream().mapToInt(Integer::intValue).toArray()),"missing or reordered overlap");
            }
        }
        var heavy=Collections.nCopies(400,new DropGrid.Box(1,-1,0,0,-.75,.25,.25));
        check(DropGrid.search(new DropGrid.Input(heavy,IntStream.range(0,400).boxed().toList())).fallback(),"dense pair limit");
        System.out.println("PASS 24,000 spatial searches vs exhaustive reference, strict AABB edges, dense fallback");
    }

    private void furnace() {
        var pending = new CookWindow(1600, 1, 200);
        check(pending.bypassQueued() && pending.bypassQueued(), "waiting admission blocked the real ticker");
        check(!pending.admit() && pending.abandoned() && !pending.bypassQueued(), "late capture reused stale heat");
        pending.advance();
        check(CookWindow.progress(pending.sample(0)) == 1, "late frame replayed vanilla heat");
        var rejected = new CookWindow(1600, 1, 200);
        rejected.abandon();
        check(!rejected.bypassQueued() && !rejected.admit(), "rejected frame blocked a new lease");
        var last = new CookWindow(1403, 198, 200);
        check(last.admit() && last.limit() == 1 && last.steps() == 2, "missing recipe boundary pulse");
        last.advance();
        long interior = last.sample(1);
        check(!last.recipeDue() && CookWindow.progress(interior) == 199
                && CookWindow.lit(interior) == 1402, "last interior step authorized the output");
        last.advance();
        check(last.recipeDue() && last.sample(1) == interior, "worker cooked instead of signalling the owner");
        last.abandon();
        check(!last.recipeDue(), "invalidated recipe still due");
        var fuel = new CookWindow(2, 198, 200);
        check(fuel.admit() && fuel.steps() == 1, "worker scheduled a fuel transition");
        fuel.advance();
        fuel.advance();
        check(!fuel.recipeDue() && CookWindow.lit(fuel.sample(1)) == 1, "predicted fuel exhaustion");
        var capped = new CookWindow(1000, 1, 202);
        check(capped.steps() == 200, "extended the bounded frame");
        var exact = new CookWindow(201, 1, 201);
        check(exact.admit() && exact.steps() == 200 && exact.limit() == 199, "missed exact 200-step boundary");
        for (int i = 0; i < 199; i++) exact.advance();
        check(!exact.recipeDue(), "recipe authorized one pulse early");
        exact.advance();
        check(exact.recipeDue() && CookWindow.progress(exact.sample(0)) == 2, "worker bypassed owner backlog");
        var random = new Random(0x0120abL);
        for (int n=0; n<2000; n++) {
            int lit=2+random.nextInt(1200), total=3+random.nextInt(500), start=1+random.nextInt(total-2);
            var heat = new CookWindow(lit,start,total);
            check(heat.admit() && !heat.bypassQueued(), "admitted window escaped its regional clock");
            boolean finish = total - start <= 200 && lit > total - start;
            check(heat.steps() == heat.limit() + (finish ? 1 : 0), "wrong frame duration");
            int consumed=0, simulated=0;
            for (int i=0; i<heat.limit()+5; i++) {
                int updates=random.nextInt(5);
                for (int j=0; j<updates; j++) {
                    boolean due = finish && simulated == heat.limit();
                    heat.advance();
                    check(heat.recipeDue() == due, "recipe signal drift");
                    simulated=Math.min(heat.limit(),simulated+1);
                }
                long state=heat.sample(consumed);
                consumed=Math.min(simulated,consumed+1);
                check(CookWindow.lit(state)==lit-consumed&&CookWindow.progress(state)==start+consumed,
                        "out-of-order counter state");
                check(CookWindow.lit(state)>0&&CookWindow.progress(state)<total,"worker crossed a recipe transition");
            }
            heat.abandon();
            long value=heat.sample(simulated);
            heat.advance();
            check(heat.sample(simulated)==value,"abandoned cook window advanced");
        }
        System.out.println("PASS 2,000 randomized cook windows, publication lag, fuel and output boundaries");
    }
}

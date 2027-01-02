package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.stream.IntStream;

/** Deterministic unit and property tests. Deliberately has no game or test dependencies. */
public final class EngineTest {
    private static int assertions;
    private static void check(boolean condition, String reason) {
        assertions++;
        if (!condition) throw new AssertionError(reason);
    }
    private static void expect(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); } catch (Throwable t) {
            check(type.isInstance(t), "Expected " + type.getName() + ", got " + t);
            return;
        }
        throw new AssertionError("Expected " + type.getName());
    }

    public static void main(String[] args) throws Exception {
        regions();
        modelCheckTopology();
        queues();
        workerSafety();
        decoders();
        failedDispatch();
        firstWorkerRace();
        assertions += DecodeAdmissionTest.run();
        assertions += new MailboxTest().run();
        assertions += new CallbackIsolationTest().run();
        assertions += new ConcurrencyTest().run();
        assertions += new ReadLeaseTest().run();
        assertions += new HandoffTraceTest().run();
        assertions += new OperationAuditTest().run();
        assertions += new SpawnGridTest().run();
        assertions += new DispatchTunerTest().run();
        assertions += new WalkSectionTest().run();
        assertions += new SupportBoxTest().run();
        assertions += new BorderCollisionTest().run();
        assertions += new CoordinatorTest().run();
        assertions += new MailboxLifecycleTest().run();
        assertions += new ClockDrainTest().run();
        assertions += ClockLaunchTest.run();
        assertions += new ClockBudgetTest().run();
        assertions += new WorkerScopeTest().run();
        assertions += new LoginPacerTest().run();
        assertions += new ChunkWarmupTest().run();
        assertions += new ArrivalHoldsTest().run();
        assertions += new FlushGroupTest().run();
        assertions += new SavePacerTest().run();
        assertions += SaveTimingsTest.run();
        assertions += new SectionEncodingTest().run();
        assertions += new BootMixinsTest().run();
        assertions += new TickQueueGuardTest().run();
        assertions += new RegionReadGuardTest().run();
        assertions += new RegionPackingTest().run();
        assertions += new CapScanTest().run();
        assertions += new SpawnTableTest().run();
        assertions += new DryVolumeTest().run();
        assertions += new PaletteCountsTest().run();
        assertions += new PackedSectionTest().run();
        assertions += new ResidentTest().run();
        assertions += new SectionOrderTest().run();
        assertions += new PacketModeTest().run();
        assertions += new LandingOrderTest().run();
        assertions += new ChunkDeltaTest().run();
        assertions += new BlockPagesTest().run();
        assertions += new TickIndexTest().run();
        assertions += new PageRetentionTest().run();
        assertions += new ExpandedPageTest().run();
        System.out.println("PASS bounded second chance for hot pages, rotating readers, saturated pool and FIFO control");
        System.out.println("PASS block page eviction, publication, late fill, owner-only admission and immediate invalidation");
        System.out.println("PASS 120,000 small query boxes, signed boundaries, sparse sections, order and excessive ranges");
        assertions += new GoalRangeTest().run();
        System.out.println("PASS 120,000 AI target searches, ties, vertical distance, invisibility and unbounded ranges");
        assertions += new CpuUsageTest().run();
        assertions += new TickHealthTest().run();
        System.out.println("PASS tick intervals, work times, event gaps, wrapped clocks, P95 and 1,200-tick moving windows");
        assertions += new DataIndexTest().run();
        System.out.println("PASS original entity data entries, writer fallback, publication and per-entity isolation");
        assertions += new TrackingFrameTest().run();
        assertions += new TrackingRangeTest().run();
        assertions += new CompatibilityTest().run();
        settings();
        settingsFiles();
        System.out.println("PASS " + assertions + " assertions");
    }
    private static void regions() {
        RegionPlan<Integer> plan = new RegionPlan<>(4);
        plan.add(-1,-1,1,1);
        plan.add(4,4,1,2);
        plan.add(0,0,1,3); // diagonal bridge
        plan.add(4000,4000,7,4);
        var groups = plan.seal();
        check(groups.size() == 2, "touching cells must be merged");
        check(groups.get(0).items().equals(List.of(4)), "weighted dispatch");
        check(groups.get(1).items().equals(List.of(1,2,3)), "stable in-group order");
        expect(UnsupportedOperationException.class, () -> groups.get(0).items().add(7));
        expect(IllegalStateException.class, () -> plan.add(0,0,5,9));
        expect(IllegalStateException.class, plan::seal);
        RegionPlan<Integer> split = new RegionPlan<>(4);
        split.add(-1,-1,1,1);
        split.add(4,4,1,2);
        check(split.seal().size()==2, "removing the bridge must split the next batch, floor negative positions");
        RegionPlan<Integer> edge = new RegionPlan<>(1);
        edge.add(Integer.MIN_VALUE, 0, 1, 1);
        edge.add(Integer.MAX_VALUE, 0, 1, 2);
        check(edge.seal().size()==2, "signed coordinate overflow");
        check(RegionPlan.pack(1,-1) != RegionPlan.pack(-1,1), "packed axes must differ");
        expect(IllegalArgumentException.class, () -> new RegionPlan<>(0));
        System.out.println("PASS boundaries, adjacency, transitive merge, split and ordering");
    }

    private static void modelCheckTopology() {
        var rand = new Random(0x4f19ab77L);
        for (int round=0; round<500; round++) {
            int width=1+rand.nextInt(10), n=1+rand.nextInt(90);
            int[] xs=new int[n], zs=new int[n], seen=new int[n];
            Arrays.fill(seen,-1);
            RegionPlan<Integer> plan = new RegionPlan<>(width);
            for (int i=0;i<n;i++) {
                int x=rand.nextInt(81)-40,z=rand.nextInt(81)-40;
                xs[i]=Math.floorDiv(x,width);
                zs[i]=Math.floorDiv(z,width);
                plan.add(x,z,1+rand.nextInt(10),i);
            }
            var groups = plan.seal();
            long lastWeight=Long.MAX_VALUE;
            for (int i=0;i<groups.size();i++) {
                var group=groups.get(i);
                check(group.weight()<=lastWeight,"weight ordering");
                lastWeight=group.weight();
                int previous=-1;
                for(int v:group.items()) {
                    check(v>previous&&seen[v]<0,"duplicate or unstable order");
                    seen[v]=i;
                    previous=v;
                }
            }
            // Independent flood fill is the reference implementation.
            boolean[] marked = new boolean[n];
            Set<Integer> unique=new HashSet<>();
            int components=0;
            for(int i=0;i<n;i++) if(!marked[i]){
                components++;
                check(unique.add(seen[i]),"unconnected regions merged");
                var queue=new ArrayDeque<Integer>();queue.add(i);marked[i]=true;
                while(!queue.isEmpty()){
                    int a=queue.remove();
                    check(seen[a]>=0&&seen[a]==seen[i],"component split or lost");
                    for(int j=0;j<n;j++)if(!marked[j]&&Math.abs(xs[a]-xs[j])<=1&&Math.abs(zs[a]-zs[j])<=1){
                        marked[j]=true;queue.add(j);
                    }
                }
            }
            check(components==groups.size(),"component count");
        }
        System.out.println("PASS 500 randomized region graphs against flood fill");
    }

    private record Event(long time, int priority, int subOrder, int id) {}
    private static void queues() {
        Random random=new Random(0x6a22bd9L);
        Comparator<Event> cmp=Comparator.comparingLong(Event::time).thenComparingInt(Event::priority).thenComparingInt(Event::subOrder);
        for(int round=0;round<2000;round++){
            PriorityQueue<Event> source=new PriorityQueue<>(cmp);
            int n=random.nextInt(200);
            for(int i=0;i<n;i++)source.add(new Event(random.nextInt(7)-3,random.nextInt(3),random.nextInt(4),i));
            PriorityQueue<Event> reference=new PriorityQueue<>(source);
            var computed=new PreparedQueue<>(source);
            computed.prepare(e->e.time()<=0);
            check(source.size()==n,"snapshot mutated source");
            check(computed.size()==n,"lost events");
            check(computed.prepared()==source.stream().filter(e->e.time()<=0).count(),"bad due count");
            while(!reference.isEmpty()&&reference.element().time()<=0){
                check(reference.peek()==computed.peek(),"tie or heap order changed at peek");
                check(reference.poll()==computed.poll(),"identity/order changed during drain");
            }
            var rest=computed.release();
            while(!reference.isEmpty())check(reference.poll()==rest.poll(),"non-due heap order changed");
            check(rest.isEmpty(),"unexpected extra entry");
            var partial=new PreparedQueue<>(source);
            partial.prepare(e->e.time()<=0);
            int count=random.nextInt(n+1);
            var exact=new PriorityQueue<>(source);
            for(int i=0;i<count;i++)check(partial.remove()==exact.remove(),"changed tick before quota");
            var left=partial.release();
            while(!exact.isEmpty())check(left.poll()==exact.remove(),"reordered equal-priority ticks at external quota");
            check(left.isEmpty(),"extra tick after quota");
            var observed=new PreparedQueue<>(source);
            observed.prepare(e->e.time()<=0);
            var ordered=new PriorityQueue<>(source);
            if(n>2){
                check(ordered.poll()==observed.poll(),"consumed another tick");
                check(Arrays.equals(ordered.toArray(),observed.toArray()),"iterator changed heap order");
                check(observed.prepared()==0,"iteration must switch back to heap");
            }
            var additional=new Event(0,1,2,-1);
            ordered.offer(additional);
            observed.offer(additional);
            while(!ordered.isEmpty())check(observed.remove()==ordered.remove(),"late insertion changed order");
            check(observed.isEmpty()&&source.size()==n,"release mutated the original heap");
        }
        // All four events compare equal. A partial drain must preserve the
        // backing heap after a read-only iteration or an unexpected offer.
        for(int consumed=0;consumed<=4;consumed++)for(int op=0;op<4;op++){
            var original=new PriorityQueue<Event>(cmp);
            for(int i=0;i<4;i++)original.add(new Event(0,0,0,i));
            var expected=new PriorityQueue<>(original);
            var pending=new PreparedQueue<>(original);
            pending.prepare(v->true);
            for(int j=0;j<consumed;j++)check(pending.poll()==expected.poll(),"exact tie prefix");
            if(op==0){
                var add=new Event(0,0,0,4);
                expected.offer(add);
                pending.offer(add);
            } else if(op==1&&!expected.isEmpty()){
                var vi=expected.iterator();var pi=pending.iterator();
                check(vi.next()==pi.next(),"iteration head mismatch");
                vi.remove();pi.remove();
            } else if(op==2)check(Arrays.equals(expected.toArray(),pending.toArray()),"inspection changed order");
            var restored=pending.release();
            check(restored==pending.release(),"non-idempotent release");
            check(pending.changed()==(consumed>0 || op==0 || op==1),"incorrect queue change after restoration");
            while(!expected.isEmpty())check(restored.remove()==expected.remove(),"equal order after release");
            check(restored.isEmpty()&&original.size()==4,"wrong pending count");
        }
        var source = new PriorityQueue<>(List.of(7,3,5));
        var edited = new PreparedQueue<>(source);
        edited.prepare(v->true);
        expect(NullPointerException.class, () -> edited.offer(null));
        check(!edited.changed(),"rejected insertion dirtied an unchanged heap");
        var it = edited.iterator();
        it.next();
        it.remove();
        edited.add(11);
        check(edited.changed() && edited.size()==source.size(),"equal-size replacement lost");
        check(edited.offer(13) && edited.release().containsAll(List.of(11,13)),"later offer skipped");
        var failed = new PreparedQueue<>(source);
        expect(IllegalStateException.class, () -> failed.prepare(v->{if(v==5)throw new IllegalStateException();return true;}));
        check(source.remove()==3&&source.remove()==5&&source.remove()==7,"failed worker mutated original");
        expect(IllegalStateException.class, ()->failed.prepare(v->true));
        System.out.println("PASS 2,000 priority queue comparisons with exact ties, partial quotas, insertion, iteration and failures");
    }
    private static void workerSafety() throws Exception {
        var pool = new BarrierPool("RF-Unit",4,Thread.currentThread().getThreadGroup());
        try {
            var threads=ConcurrentHashMap.<String>newKeySet();
            var barrier=new CyclicBarrier(4);
            var array=new AtomicIntegerArray(4096);
            var items=IntStream.range(0,4096).boxed().toList();
            pool.run(List.of(0),i->{});
            check(pool.stats().peak()==1,"peak must measure actual overlap, not pool width");
            pool.run(items,i->{
                if(i<4){
                    try {barrier.await(5,TimeUnit.SECONDS);} catch(Exception e){throw new RuntimeException(e);}
                }
                threads.add(Thread.currentThread().getName());
                array.incrementAndGet(i);
            });
            check(threads.size()==4&&pool.stats().peak()==4,"jobs did not overlap");
            for(int i=0;i<array.length();i++)check(array.get(i)==1,"job lost or executed twice");
            var count=new AtomicInteger();
            pool.run(List.of(1,2,3,4),a->pool.run(List.of(1,2,3),b->count.incrementAndGet()));
            check(count.get()==12,"nested submit must run inline");
            count.set(0);
            var before=pool.stats();
            expect(IllegalStateException.class, ()->pool.run(items,i->{
                count.incrementAndGet();
                if(i==150)throw new IllegalStateException("intentional");
            }));
            check(count.get()==items.size(),"failed batch did not join all jobs");
            var after=pool.stats();
            check(after.peak()==4 && after.tasks()-before.tasks()==items.size()
                    && after.batches()==before.batches()+1 && after.failures()==before.failures()+1,
                    "saturated peak lost task or failure accounting");
            var active=new CountDownLatch(1);
            var release=new CountDownLatch(1);
            var left=new AtomicBoolean();
            var interrupted=new AtomicBoolean();
            var caller=new Thread(()->{
                pool.run(List.of(1),i->{
                    active.countDown();
                    await(release);
                });
                left.set(true);
                interrupted.set(Thread.currentThread().isInterrupted());
            });
            caller.start();
            check(active.await(5,TimeUnit.SECONDS),"worker did not start");
            caller.interrupt();
            try { caller.join(40); check(!left.get(),"interrupt escaped barrier"); }
            finally { release.countDown(); }
            caller.join(5000);
            check(left.get()&&interrupted.get(),"coordinator interrupt flag not restored");
            var gate=new CountDownLatch(1);
            count.set(0);
            expect(IllegalArgumentException.class,()->pool.run(List.of(1,2),i->{await(gate);count.incrementAndGet();},
                    ()->{try{throw new IllegalArgumentException("coordinator failure");}finally{gate.countDown();}}));
            check(count.get()==2,"failed coordinator did not join levels");
            var producers=Executors.newFixedThreadPool(12);
            try{
                count.set(0);
                var launch=new CountDownLatch(1);
                List<Future<?>> futures=new ArrayList<>();
                for(int i=0;i<12;i++)futures.add(producers.submit(()->{
                    await(launch);
                    for(int batch=0;batch<40;batch++)pool.run(items.subList(0,256),item->count.incrementAndGet());
                }));
                launch.countDown();
                for(var f:futures)f.get(20,TimeUnit.SECONDS);
                check(count.get()==12*40*256,"concurrent level batches lost work");
            }finally{producers.shutdownNow();}
        } finally { pool.close(); }
        pool.close();
        check(pool.stats().threads()==0,"workers leaked");
        expect(RejectedExecutionException.class,()->pool.run(List.of(1),i->{}));
        var gated = new BarrierPool("RF-Gated", 1, Thread.currentThread().getThreadGroup());
        var callers = Executors.newFixedThreadPool(9, task -> {
            var thread = new Thread(task, "RF-Gated-caller");
            thread.setDaemon(true);
            return thread;
        });
        var release = new CountDownLatch(1);
        var finishInline = new CountDownLatch(1);
        try {
            var worker = new AtomicReference<Thread>();
            gated.run(List.of(0),i->worker.set(Thread.currentThread()));
            gated.run(List.of(1,2),i->check(gated.stats().tasks()==i,"completed job not visible during batch"));
            var started = new CountDownLatch(9);
            var inline = new CountDownLatch(4);
            var finished = new CountDownLatch(5);
            var completed = new AtomicIntegerArray(9);
            var futures = new ArrayList<Future<?>>();
            for (int i = 0; i < 9; i++) {
                int id = i;
                var admitted = new CountDownLatch(1);
                futures.add(callers.submit(() -> {
                    var submitter = Thread.currentThread();
                    var gate = new CountDownLatch(1);
                    gated.run(List.of(id), v -> {
                        if (v == 0) admitted.countDown();
                        await(gate);
                        if (Thread.currentThread() != (v < 5 ? worker.get() : submitter))
                            throw new AssertionError("Wrong gated lane thread for job " + v);
                        if (v >= 5) { inline.countDown(); await(finishInline); }
                        completed.incrementAndGet(v);
                    }, () -> {
                        if (id != 0) admitted.countDown();
                        started.countDown();
                        try { await(release); } finally { gate.countDown(); }
                    });
                    finished.countDown();
                }));
                // Occupy the worker first, then fill its four queue slots before forcing overflow.
                if (id < 5) await(admitted);
            }
            check(started.await(3, TimeUnit.SECONDS), "A rejected lane ran before its own gate opened");
            release.countDown();
            await(inline);
            await(finished);
            var closing = new CountDownLatch(2);
            var returned = new CountDownLatch(1);
            var closers = new ArrayList<Future<Boolean>>();
            for (boolean interrupt : new boolean[]{true,false}) closers.add(callers.submit(() -> {
                closing.countDown();
                await(closing);
                if (interrupt) Thread.currentThread().interrupt();
                try { gated.close(); }
                finally { returned.countDown(); }
                return Thread.currentThread().isInterrupted() == interrupt;
            }));
            await(closing);
            CoordinatorTest.awaitClosing(gated);
            check(!returned.await(250, TimeUnit.MILLISECONDS), "BarrierPool.close returned before inline overflow was released");
            finishInline.countDown();
            for (var closer : closers) check(closer.get(5, TimeUnit.SECONDS), "close changed caller interrupt status");
            for (var future : futures) future.get(5, TimeUnit.SECONDS);
            for (int i = 0; i < 9; i++) check(completed.get(i) == 1, "Busy pool lost or replayed gated job " + i);
            check(gated.stats().threads() == 0, "Gated worker survived close");
        } finally {
            release.countDown();
            finishInline.countDown();
            try { callers.submit(gated::close).get(5, TimeUnit.SECONDS); }
            finally { callers.shutdownNow(); }
        }
        System.out.println("PASS lifecycle, backpressure, overlap, nested jobs, interruption and exception barriers");
    }
    private static void await(CountDownLatch latch) {
        try {if (!latch.await(5,TimeUnit.SECONDS))throw new AssertionError("barrier timeout");}
        catch(InterruptedException e){throw new AssertionError(e);}
    }
    private static void decoders() throws Exception {
        var callbacks = Executors.newSingleThreadExecutor(task -> new Thread(task, "RF-I/O-callback"));
        var owner = Thread.currentThread();
        var done = new AtomicInteger();
        var start = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var pool = new DecodePool(2, owner.getThreadGroup(), callbacks);
        try {
            var futures = new ArrayList<CompletableFuture<Integer>>();
            var prepared = new AtomicInteger();
            for (int i = 0; i < 6; i++) {
                futures.add(pool.submit(() -> {
                    start.countDown();
                    await(release);
                    return done.incrementAndGet();
                }, value -> {
                    if (Thread.currentThread()==owner || value<=0) throw new AssertionError("owner did preparation");
                    prepared.incrementAndGet();
                }));
            }
            check(start.await(3,TimeUnit.SECONDS), "Decoders did not overlap");
            check(pool.submit(Thread::currentThread, v->{throw new AssertionError("inline preparation");}).get()
                    ==owner,"Full queue did not apply backpressure");
            var relay = futures.get(0).thenApply(value -> Thread.currentThread().getName());
            futures.get(2).cancel(false); // the buffer must still be read and closed
            release.countDown();
            check(relay.get(5,TimeUnit.SECONDS).equals("RF-I/O-callback"), "Callback ran on decoder");
            for (var job : futures) if (!job.isCancelled()) job.get(5,TimeUnit.SECONDS);
            var failed=pool.submit(() -> { throw new java.io.IOException("invalid NBT"); });
            expect(CompletionException.class, failed::join);
            pool.close();
            check(done.get() == 6, "Queued decode lost during completion/cancellation");
            check(prepared.get()==6,"preparation stays on the bounded decoder");
            check(pool.submit(Thread::currentThread).get() == owner, "Late read dropped");
            check(pool.status().contains("decodePeak=2") && pool.status().contains("decodeErrors=1"), "Decode stats");
        } finally {
            release.countDown();
            pool.close();
            callbacks.shutdownNow();
        }
        System.out.println("PASS concurrent decoding, saturation, callback isolation, failure and shutdown");
    }
    private static void failedDispatch() throws Exception {
        var owner = Thread.currentThread();
        var group = owner.getThreadGroup();
        var hook = new InheritableThreadLocal<RuntimeException>() {
            @Override protected RuntimeException childValue(RuntimeException failure) { throw failure; }
        };
        for (var failure : List.of(new IllegalStateException("factory"), new RejectedExecutionException("factory"))) {
            var calls = new AtomicInteger();
            var opened = new AtomicBoolean();
            try (var barrier = new BarrierPool("RF-Launch", 1, group);
                 var decoder = new DecodePool(1, group, Runnable::run)) {
                hook.set(failure);
                try {
                    try {
                        barrier.run(List.of(1, 2), i -> {
                            if (barrier.inWorker() && opened.get() && Thread.currentThread() == owner) calls.incrementAndGet();
                        }, () -> opened.set(true));
                        throw new AssertionError("Lost barrier launch failure");
                    } catch (RuntimeException expected) {
                        check(expected == failure && calls.get() == 2 && barrier.stats().failures() == 1,
                                "Recover the first job after the coordinator and propagate its launch failure");
                    }
                    var result = decoder.submit(Thread::currentThread, t -> { throw new AssertionError("inline preparation"); });
                    check(result.isDone() && result.join() == owner, "Failed launch must close the caller's buffer inline");
                } finally { hook.remove(); }
                check(decoder.submit(Thread::currentThread).get(5, TimeUnit.SECONDS) != owner, "Retry lost a decoder");
                barrier.run(List.of(3), i -> calls.incrementAndGet());
                check(calls.get() == 3 && barrier.stats().tasks() == 3, "A recovered lane was replayed");
            }
        }
        var waiting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = new DecodePool(1, group, notify -> {
            waiting.countDown();
            await(release);
            throw new IllegalStateException("delivery");
        })) {
            var first = pool.submit(Thread::currentThread);
            try {
                check(waiting.await(5, TimeUnit.SECONDS), "No publication attempt");
                var reply = first.thenApply(reader -> {
                    if (Thread.currentThread() == reader) throw new AssertionError("Listener retained the decoder");
                    try { return pool.submit(() -> 42).get(5, TimeUnit.SECONDS); }
                    catch (Exception failure) { throw new CompletionException(failure); }
                });
                release.countDown();
                check(reply.get(8, TimeUnit.SECONDS) == 42, "Nested read lost after rejected publication");
            } finally { release.countDown(); }
        }
        System.out.println("PASS barrier admission, decoder recovery and nested publication");
    }

    private static void firstWorkerRace() throws Exception {
        var group = Thread.currentThread().getThreadGroup();
        var callers = Executors.newFixedThreadPool(2, job -> {
            var t = new Thread(group, job, "RF-Launch-caller", 0L, false);
            t.setDaemon(true);
            return t;
        });
        try {
            callers.submit(() -> {
                try (var barrier = new BarrierPool("RF-First", 1, group);
                     var decoder = new DecodePool(1, group, Runnable::run)) {
                    for (boolean decode : new boolean[]{false, true}) {
                        var failure = new AssertionError("first worker failed");
                        var calls = new AtomicIntegerArray(2);
                        java.util.function.IntConsumer submit = id -> {
                            var owner = Thread.currentThread();
                            Runnable mark = () -> calls.updateAndGet(id, n -> n == 0 && Thread.currentThread() == owner ? 1 : -1);
                            if (decode) {
                                var reply = decoder.submit(() -> { mark.run(); return id; },
                                        v -> calls.set(id, -1));
                                if (!reply.isDone() || reply.join() != id) throw new AssertionError("stranded buffer");
                            } else {
                                var open = new AtomicBoolean();
                                barrier.run(List.of(id), i -> {
                                    if (open.get() && barrier.inWorker()) mark.run();
                                    else calls.set(id, -1);
                                }, () -> open.set(true));
                            }
                        };
                        var hook = new InheritableThreadLocal<Boolean>() {
                            @Override protected Boolean childValue(Boolean value) {
                                // B must finish on its own caller before A's factory can fail.
                                try { callers.submit(() -> submit.accept(1)).get(3, TimeUnit.SECONDS); }
                                catch (Exception e) { throw new AssertionError("blocked first-worker contender", e); }
                                throw failure;
                            }
                        };
                        hook.set(true);
                        try { submit.accept(0); throw new AssertionError("lost first-worker failure"); }
                        catch (AssertionError e) { if (e != failure || e.getSuppressed().length != 0) throw e; }
                        finally { hook.remove(); }
                        check(calls.get(0) == 1 && calls.get(1) == 1, "first-worker fallback on wrong caller or replayed");
                    }
                    decoderCallbacks(decoder);
                }
            }).get(12, TimeUnit.SECONDS);
        } finally { callers.shutdownNow(); }
    }

    private static void decoderCallbacks(DecodePool pool) {
        var owner = Thread.currentThread();
        var hook = new InheritableThreadLocal<Boolean>() {
            @Override protected Boolean childValue(Boolean value) {
                expect(IllegalStateException.class, pool::close);
                return value;
            }
        };
        var release = new CountDownLatch(1);
        hook.set(true);
        try {
            var first = pool.submit(() -> { await(release); return Thread.currentThread(); });
            var listener = first.thenAccept(worker -> {
                check(worker != owner && worker == Thread.currentThread(), "direct publication left its decoder");
                expect(IllegalStateException.class, pool::close);
                var nested = pool.submit(Thread::currentThread, t -> { throw new AssertionError("inline preparation"); });
                check(nested.isDone() && nested.join() == worker, "listener queued behind its own decoder");
            });
            var next = pool.submit(Thread::currentThread);
            check(!next.isDone(), "external read did not queue");
            release.countDown();
            listener.join();
            check(next.join() == first.join(), "rejected close stopped the worker");
        } finally {
            hook.remove();
            release.countDown();
        }
    }

    private static void settingsFiles() throws Exception {
        var folder=java.nio.file.Files.createTempDirectory("regionforge-config-");
        var file=folder.resolve("regionforge.properties");
        try {
            var defaults=Settings.load(file);
            check(defaults.enabled() && defaults.paletteCounts() && defaults.skipStoredHeights(),"first launch");
            for (String prefix : List.of("",String.valueOf((char)0xfeff))) {
                String config=prefix+"enabled=false\r\nworkers=3\r\n# 中文\r\n";
                java.nio.file.Files.writeString(file,config);
                var read=Settings.load(file);
                check(!read.enabled() && read.workers()==3,"the first policy survives a UTF-8 BOM");
                check(java.nio.file.Files.readString(file).equals(config),"do not rewrite a valid policy");
            }
            for (String bad : List.of("\0\0","enabled=false\nworkers=1\n\0","\0enabled=false\n",
                    "# "+(char)0xfeff+"\n"+(char)0xfeff+"enabled=false\n")) {
                java.nio.file.Files.writeString(file,bad);
                boolean rejected=false;
                try { Settings.load(file); }
                catch (java.io.IOException | IllegalArgumentException expected) { rejected=true; }
                check(rejected && java.nio.file.Files.readString(file).equals(bad),"reject damaged policy without replacing it");
            }
            System.out.println("PASS UTF-8 configuration, BOM, corrupt files and retained original policy");
        } finally {
            java.nio.file.Files.deleteIfExists(file);
            java.nio.file.Files.deleteIfExists(folder);
        }
    }
    private static void settings(){
        var p=new Properties();
        var a=Settings.parse(p,256);
        check(a.workers()==8&&Settings.parse(p,1).workers()==1,"worker auto sizing");
        check(a.entityTicks() && a.independentTasks() && a.itemMerges(),"new feature defaults");
        check(a.circuits() && a.randomTicks() && a.minRandomTicks()==16 && a.idleVillagers(),"live tick defaults");
        check(a.entityClocks() && !Settings.disabled().entityClocks(), "entity clock defaults");
        check(a.blockEntityClocks() && !Settings.disabled().blockEntityClocks(), "block entity clock defaults");
        var noBlocks = new Properties();
        noBlocks.setProperty("block-entity-clocks","false");
        var withoutBlocks = Settings.parse(noBlocks,8);
        check(!withoutBlocks.blockEntityClocks() && withoutBlocks.entityClocks() && withoutBlocks.machineTicks()
                && withoutBlocks.campfireClocks(), "block entity clocks are individually gated");
        var attached = new Properties();
        attached.setProperty("entity-clocks","false");
        var noActors = Settings.parse(attached,8);
        check(!noActors.entityClocks() && noActors.playerClocks() && noActors.entityTicks(), "separate entity clocks");
        check(a.centerFirst() && !Settings.disabled().centerFirst(), "distant move policy");
        var standardOrder=new Properties();
        standardOrder.setProperty("center-first-transfers","false");
        check(!Settings.parse(standardOrder,8).centerFirst(), "can restore vanilla watch order");
        check(!a.fastPackets() && !Settings.disabled().fastPackets(), "fast compression must be opt-in");
        var fastPackets = new Properties();
        fastPackets.setProperty("fast-packet-compression","true");
        check(Settings.parse(fastPackets,8).fastPackets(), "fast compression explicitly enabled");
        check(a.sectionQueries() && !Settings.disabled().sectionQueries(), "section query defaults");
        var noSections = new Properties();
        noSections.setProperty("small-section-queries","false");
        check(!Settings.parse(noSections,8).sectionQueries() && Settings.parse(noSections,8).goalPlayerFilter(), "separate section query guard");
        check(a.goalPlayerFilter() && !Settings.disabled().goalPlayerFilter(), "goal filter defaults");
        var noGoals = new Properties();
        noGoals.setProperty("goal-player-filter", "false");
        check(!Settings.parse(noGoals,8).goalPlayerFilter() && Settings.parse(noGoals,8).entityDataIndex(),
                "independent AI goal filter");
        check(a.entityDataIndex() && !Settings.disabled().entityDataIndex(), "data index defaults");
        Properties dataIndex = new Properties();
        dataIndex.setProperty("entity-data-index", "false");
        check(!Settings.parse(dataIndex,8).entityDataIndex() && Settings.parse(dataIndex,8).trackingWindow(), "independent data index guard");
        check(a.trackingWindow() && !Settings.disabled().trackingWindow(), "tracking filter defaults");
        var noWindow = new Properties();
        noWindow.setProperty("tracking-window","false");
        check(!Settings.parse(noWindow,8).trackingWindow() && Settings.parse(noWindow,8).fastTracking(),
                "tracking filter independently switchable");
        check(a.fastTracking() && !Settings.disabled().fastTracking(), "tracking defaults and failsafe");
        check(a.settledPoiReads() && !Settings.disabled().settledPoiReads(), "stable POI defaults and failsafe");
        check(!a.adaptiveDispatch() && !Settings.disabled().adaptiveDispatch(),"entity timing is opt in");
        var timedDispatch = new Properties();
        timedDispatch.setProperty("adaptive-entity-batches","true");
        check(Settings.parse(timedDispatch,8).adaptiveDispatch(),"enable entity timing");
        check(a.paletteCounts() && !Settings.disabled().paletteCounts(),"palette count defaults");
        check(a.uniformSectionWrites() && !Settings.disabled().uniformSectionWrites(),"uniform saves default and bypass");
        check(a.paceSaves() && !Settings.disabled().paceSaves(),"paced autosave default and bypass");
        check(a.parallelFlush() && !Settings.disabled().parallelFlush(),"flush default and bypass");
        check(a.randomIndex() && !Settings.disabled().randomIndex(),"random lookup default and bypass");
        var conservative=new Properties();
        conservative.setProperty("random-tick-index","false");
        conservative.setProperty("parallel-region-flush","false");
        conservative.setProperty("paced-autosave","false");
        var noIndex=Settings.parse(conservative,8);
        check(!noIndex.randomIndex() && !noIndex.parallelFlush() && !noIndex.paceSaves() && noIndex.randomTicks()
                && noIndex.blockPages() && noIndex.uniformSectionWrites(),"independent read and write controls");
        check(a.arrivalHolds() && !Settings.disabled().arrivalHolds(),"arrival defaults and bypass");
        var noHolds=new Properties();
        noHolds.setProperty("arrival-holds","false");
        check(!Settings.parse(noHolds,8).arrivalHolds() && Settings.parse(noHolds,8).uniformSectionWrites(),
                "arrival holds switch is independent");
        check(a.mixedSectionWrites() && !Settings.disabled().mixedSectionWrites(),"mixed saves default and bypass");
        var remapOff=new Properties();
        remapOff.setProperty("mixed-section-writes","false");
        var plainMap=Settings.parse(remapOff,8);
        check(!plainMap.mixedSectionWrites()&&plainMap.uniformSectionWrites(),"mixed saves have their own switch");
        var mixedOnly=new Properties();
        mixedOnly.setProperty("uniform-section-writes","false");
        var vanillaPack=Settings.parse(mixedOnly,8);
        check(!vanillaPack.uniformSectionWrites() && vanillaPack.mixedSectionWrites() && vanillaPack.paletteCounts() && vanillaPack.prepareCounts(),
                "save packing can be disabled independently of read optimization");
        var paletteGate=new Properties();
        paletteGate.setProperty("section-palette-counts","false");
        var withoutPalette=Settings.parse(paletteGate,8);
        check(!withoutPalette.paletteCounts() && withoutPalette.blockPages() && withoutPalette.drySectionScan(),"independent palette switch");
        check(a.prepareCounts() && !Settings.disabled().prepareCounts(),"prepared count defaults");
        var detached=new Properties();
        detached.setProperty("prepare-section-counts","false");
        var direct=Settings.parse(detached,8);
        check(!direct.prepareCounts() && direct.paletteCounts() && direct.chunkReads() &&
                direct.skipStoredHeights(),"independent detached count switch");
        check(a.skipStoredHeights() && !Settings.disabled().skipStoredHeights(),"stored heightmap defaults");
        var heightGate=new Properties();
        heightGate.setProperty("skip-stored-heightmaps","false");
        var withVanillaHeights=Settings.parse(heightGate,8);
        check(!withVanillaHeights.skipStoredHeights() && withVanillaHeights.paletteCounts()
                && withoutPalette.skipStoredHeights(),"independent heightmap switch");
        check(a.drySectionScan() && !Settings.disabled().drySectionScan(),"dry section defaults");
        var sectionGate=new Properties();
        sectionGate.setProperty("dry-section-filter","false");
        var withoutDry=Settings.parse(sectionGate,8);
        check(!withoutDry.drySectionScan() && withoutDry.movementScan() && withoutDry.emptyFluidFinish(),"separate fluid guards");
        check(a.movementScan() && !Settings.disabled().movementScan(),"collision scan defaults");
        var movements=new Properties();
        movements.setProperty("movement-block-search","false");
        var limited=Settings.parse(movements,8);
        check(!limited.movementScan() && limited.chunkDelta() && limited.supportLookup(),"movement lookup independent");
        check(a.chunkDelta() && !Settings.disabled().chunkDelta(), "watch delta defaults");
        Properties stockMove = new Properties();
        stockMove.setProperty("chunk-watch-delta","false");
        check(!Settings.parse(stockMove,8).chunkDelta(), "watch delta override");
        check(a.supportLookup() && !Settings.disabled().supportLookup(), "support search default");
        Properties stockSupport = new Properties();
        stockSupport.setProperty("supporting-block-search","false");
        check(!Settings.parse(stockSupport,8).supportLookup(), "support override");
        check(a.emptyFluidFinish() && !Settings.disabled().emptyFluidFinish(),"dry finish default");
        Properties stockFluids = new Properties();
        stockFluids.setProperty("empty-fluid-finish","false");
        check(!Settings.parse(stockFluids,8).emptyFluidFinish(),"dry finish override");
        check(a.walkNeighbours() && !Settings.disabled().walkNeighbours(),"walk scan default");
        var vanillaWalk = new Properties();
        vanillaWalk.setProperty("walk-neighbour-filter","false");
        check(!Settings.parse(vanillaWalk,8).walkNeighbours(),"walk scan override");
        check(a.spawnCandidates() && !Settings.disabled().spawnCandidates(),"spawn filter default");
        var tableOptions=new Properties();
        check(a.spawnTables() && !Settings.disabled().spawnTables(),"spawn tables default");
        tableOptions.setProperty("reuse-spawn-tables","false");
        check(!Settings.parse(tableOptions,8).spawnTables() && Settings.parse(tableOptions,8).localCaps(),"independent spawn tables");
        var capOptions=new Properties();
        check(a.localCaps() && !Settings.disabled().localCaps(),"local cap default");
        capOptions.setProperty("local-mob-cap-scan","false");
        check(!Settings.parse(capOptions,8).localCaps(),"local cap switch");
        var plainSpawn = new Properties();
        plainSpawn.setProperty("spawn-player-filter","false");
        check(!Settings.parse(plainSpawn,8).spawnCandidates(),"disable spawn filter");
        check(a.ownerBatching() && !Settings.disabled().ownerBatching(), "owner batching default");
        Properties immediate = new Properties();
        immediate.setProperty("owner-batching","false");
        check(!Settings.parse(immediate,8).ownerBatching(), "immediate wakeup override");
        check(a.leaseChunkCache() && !Settings.disabled().leaseChunkCache(), "lease cache defaults and failsafe");
        Properties graphReads = new Properties();
        graphReads.setProperty("lease-chunk-cache", "false");
        check(!Settings.parse(graphReads, 8).leaseChunkCache(), "lease cache independently switchable");
        graphReads.setProperty("settled-poi-reads", "false");
        check(!Settings.parse(graphReads, 8).settledPoiReads(), "stable POI queries independently switchable");
        Properties tracking = new Properties();
        tracking.setProperty("fast-tracking", "false");
        check(!Settings.parse(tracking, 8).fastTracking(), "tracking is independently switchable");
        check(!Settings.disabled().circuits() && !Settings.disabled().randomTicks(), "disabled live callbacks");
        for (String key : List.of("entity-ticks","idle-villagers","independent-tasks","independent-item-merges","independent-furnaces",
                "parallel-scheduled-callbacks","parallel-circuits","parallel-random-ticks","hopper-transfers","fast-tracking","settled-poi-reads","lease-chunk-cache","owner-batching","spawn-player-filter","local-mob-cap-scan","reuse-spawn-tables","adaptive-entity-batches","walk-neighbour-filter","empty-fluid-finish","supporting-block-search","chunk-watch-delta","movement-block-search","dry-section-filter","section-palette-counts","uniform-section-writes","skip-stored-heightmaps","prepare-section-counts")) {
            p.clear(); p.setProperty(key,"unsafe");
            expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        }
        p.clear(); p.setProperty("min-merge-items","1");
        expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        p.clear(); p.setProperty("min-random-ticks","1");
        expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        p.clear(); p.setProperty("min-entities","0");
        expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        p.clear();
        check(a.untrusted(List.of("minecraft","forge","regionforge")).isEmpty(),"base server policy");
        check(a.untrusted(List.of("forge","other")).equals(Set.of("other")),"unknown mod bypass");
        p.setProperty("trusted-mods"," allowed, allowed ,another");
        check(Settings.parse(p,12).untrusted(List.of("allowed","another","unapproved")).equals(Set.of("unapproved")),"exact allowlist");
        p.setProperty("trusted-mods","*");
        expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        p.clear();p.setProperty("enabled","on");
        expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        p.clear();p.setProperty("cell-chunks","-1");
        expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        p.clear();p.setProperty("parallel-dimensions","force");
        expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        p.clear();p.setProperty("workers","500");
        expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        check(!Settings.disabled().enabled()&&!Settings.disabled().machineTicks(),"invalid config policy");
        p.clear();p.setProperty("parallel-chunk-reads","false");
        check(!Settings.parse(p,8).chunkReads(),"Disabled reads ignored");
        p.setProperty("parallel-chunk-reads","yes");
        expect(IllegalArgumentException.class,()->Settings.parse(p,8));
        System.out.println("PASS configuration and exact mod trust policy");
    }
}

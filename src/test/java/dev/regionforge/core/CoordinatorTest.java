package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** A pool owner must not queue work behind workers waiting for that owner. */
final class CoordinatorTest {
    private final AtomicInteger checks=new AtomicInteger();
    private void check(boolean ok,String message) {
        if(!ok)throw new AssertionError(message);
        checks.incrementAndGet();
    }

    int run() throws Exception {
        // Bound any future regression without interrupting or replaying a
        // server task. Test pools and this harness all use daemon threads.
        for(String name:List.of("coordinator","owner","nested failure","service failure","fixed bounds","cross-pool")){
            var attempt=new FutureTask<Void>(()->{scenario(name);return null;});
            var caller=new Thread(attempt,"rf-nesting-test");
            caller.setDaemon(true);
            caller.start();
            try {attempt.get(6,TimeUnit.SECONDS);}
            catch(TimeoutException stuck){throw new AssertionError("Same-pool deadlock: "+name,stuck);}
        }
        System.out.println("PASS nested coordinator and owner callbacks, service failure, fixed bounds and pool reuse");
        return checks.get();
    }

    private void scenario(String name) {
        var owner=Thread.currentThread();
        try(var pool=new BarrierPool("rf-nested",2,owner.getThreadGroup())){
            switch(name){
                case "coordinator" -> {
                    var both=new CountDownLatch(2);
                    var release=new CountDownLatch(1);
                    var visits=new ArrayList<Integer>();
                    pool.run(List.of(0,1),i->{
                        both.countDown();
                        await(release);
                    },()->{
                        await(both);
                        try {
                            pool.run(List.of(2,3),i->{
                                check(Thread.currentThread()==owner&&!pool.inWorker(),"wrong nested coordinator thread");
                                visits.add(i);
                            },()->visits.add(1));
                        } finally {release.countDown();}
                    });
                    check(visits.equals(List.of(1,2,3)),"out-of-order nested jobs");
                    check(pool.stats().tasks()==2,"recursive work was queued");
                }
                case "owner" -> {
                    for(boolean batching:new boolean[]{true,false}){
                        var gate=new OwnerGate(batching);
                        var both=new CountDownLatch(2);
                        var visits=new AtomicIntegerArray(6);
                        gate.run(pool,List.of(0,1),i->gate.read(i,id->{
                            both.countDown();
                            await(both);
                            int response=gate.call(()->{
                                check(Thread.currentThread()==owner&&!pool.inWorker(),"writer is not owner");
                                gate.run(pool,List.of(id*3,id*3+1,id*3+2),
                                        j->{throw new AssertionError("queued recursive owner visitor");},
                                        j->{check(gate.onOwner(),"no writer");visits.incrementAndGet(j);});
                                return id+10;
                            });
                            check(response==id+10&&pool.inWorker(),"lost worker context");
                        }),i->{throw new AssertionError("outer job was inline");});
                        for(int i=0;i<6;i++)check(visits.get(i)==1,"lost or duplicate exclusive work");
                        check(gate.handoffs()==2,"unexpected owner handoffs");
                    }
                }
                case "nested failure" -> {
                    var marker=new AssertionError("intentional");
                    try {
                        pool.run(List.of(0),i->{},()->pool.run(List.of(1),i->{throw marker;}));
                        throw new AssertionError("hidden failure");
                    }catch(AssertionError observed){check(observed==marker,"failure identity");}
                    check(pool.stats().failures()==1,"double counted nested failure");
                    for(boolean fromWorker:new boolean[]{false,true}){
                        var visits=new ArrayList<Integer>();
                        var first=new IllegalStateException("nested start");
                        var later=new AssertionError("nested job");
                        Runnable inner=()->pool.run(List.of(1,2,3),i->{
                            visits.add(i);
                            if(i==1)throw later;
                            if(i==2)throw first;
                        },()->{visits.add(0);throw first;});
                        try {
                            if(fromWorker)pool.run(List.of(0),i->inner.run());
                            else pool.run(List.of(0),i->{},inner);
                            throw new AssertionError("lost nested errors");
                        } catch(IllegalStateException caught) {
                            check(caught==first,"nested coordinator exception identity");
                            check(visits.equals(List.of(0,1,2,3)),"nested failure abandoned later jobs");
                            check(Arrays.equals(caught.getSuppressed(),new Throwable[]{later}),"suppressed failures");
                        }
                    }
                    check(pool.stats().failures()==3,"nested failure count");
                    pool.run(List.of(1),i->{},()->{
                        try {pool.close();throw new AssertionError("closed active coordinator");}
                        catch(IllegalStateException expected){check(!pool.inWorker(),"coordinator reported as worker");}
                    });
                }
                case "service failure" -> {
                    var running=new CountDownLatch(2);
                    var release=new CountDownLatch(1);
                    var finished=new CountDownLatch(2);
                    var first=new IllegalStateException("owner service failure");
                    var later=new AssertionError("late worker failure");
                    var calls=new AtomicInteger();
                    var visits=new AtomicIntegerArray(5);
                    try {
                        pool.runServicing(List.of(0,1,2,3,4),i->{
                            visits.incrementAndGet(i);
                            if(i<2){
                                running.countDown();
                                try { await(release); }
                                finally { finished.countDown(); }
                            }
                            if(i==2)throw later;
                        },()->{
                            if(calls.incrementAndGet()==1){
                                await(running);
                                owner.interrupt();
                                throw first;
                            }
                            release.countDown();
                        });
                        throw new AssertionError("service failure was lost");
                    } catch(IllegalStateException caught) {
                        check(caught==first,"wrong service failure");
                        check(finished.getCount()==0,"barrier returned with accepted workers still running");
                        check(calls.get()>=2,"handoff service stopped after the first failure");
                        check(Thread.interrupted(),"caller interrupt was lost");
                        for(int i=0;i<visits.length();i++)check(visits.get(i)==1,"accepted job lost or replayed");
                        check(Arrays.equals(caught.getSuppressed(),new Throwable[]{later}),"late worker failure was lost");
                        check(pool.stats().failures()==1&&pool.stats().tasks()==5,"failed service counters");
                    } finally {
                        Thread.interrupted();
                        release.countDown();
                    }
                }
                case "fixed bounds" -> {
                    for(int size:new int[]{1,2,3,19,64}){
                        var bounds=new AtomicInteger();
                        var visits=new AtomicIntegerArray(size);
                        List<Integer> input=new AbstractList<>(){
                            public int size(){ bounds.incrementAndGet(); return size; }
                            public Integer get(int i){ return Objects.checkIndex(i,size); }
                        };
                        pool.run(input,visits::incrementAndGet);
                        check(bounds.get()==1,"job bounds were reread on the workers");
                        for(int i=0;i<size;i++)check(visits.get(i)==1,"lane coverage");
                    }
                }
                case "cross-pool" -> {
                    try(var separate=new BarrierPool("rf-separate",1,owner.getThreadGroup())){
                        pool.run(List.of(0),i->{},()->separate.run(List.of(1),
                            i->check(separate.inWorker()&&Thread.currentThread()!=owner,"unrelated pool serialized")));
                    }
                }
                default -> throw new AssertionError(name);
            }
            check(!pool.inWorker(),"coordinator context leaked");
            pool.run(List.of(0,1),i->check(pool.inWorker()&&Thread.currentThread()!=owner,"pool could not resume"));
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if(!latch.await(3,TimeUnit.SECONDS))throw new AssertionError("nested work queued behind a blocked worker");
        } catch(InterruptedException ex){throw new AssertionError(ex);}
    }
}

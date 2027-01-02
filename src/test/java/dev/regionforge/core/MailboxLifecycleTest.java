package dev.regionforge.core;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Exercise shutdown within a wave and submissions from synchronous callbacks. */
final class MailboxLifecycleTest {
    private int checks;
    private void check(boolean ok,String reason){
        if(!ok)throw new AssertionError(reason);
        checks++;
    }
    private static class Job implements RegionMailbox.Work<String> {
        private final int x;
        Job(int x){this.x=x;}
        public RegionMailbox.Location<String> capture(){return new RegionMailbox.Location<>("world",x,0);}
        public void compute(){}
        public boolean commit(){return true;}
    }
    private void result(RegionTask task,Outcome expected){
        var future=task.result().toCompletableFuture();
        check(future.isDone()&&future.join()==expected,"ticket outcome "+expected);
        check(!task.cancel(),"completed ticket reopened");
    }
    private void captureClose(BarrierPool pool,boolean parallel){
        var box=new RegionMailbox<String>(pool,4,32,8);
        var events=new ArrayList<String>();
        var late=new AtomicInteger();
        var tasks=new ArrayList<RegionTask>();
        for(int i=0;i<10;i++){
            int id=i;
            tasks.add(box.submit(new Job(i*80){
                @Override public RegionMailbox.Location<String> capture(){
                    events.add("capture"+id);
                    if(id==1)box.close();
                    return super.capture();
                }
                @Override public void compute(){late.incrementAndGet();}
                @Override public boolean commit(){late.incrementAndGet();return true;}
            }));
        }
        var completes=new AtomicInteger();
        for(var task:tasks)task.result().whenComplete((r,e)->completes.incrementAndGet());
        check(tasks.get(4).cancel(),"cancel");
        long before=pool.stats().batches();
        box.drain(parallel);
        check(events.equals(List.of("capture0","capture1")),"late capture after shutdown "+events);
        check(pool.stats().batches()==before,"stopped wave reached worker pool");
        check(late.get()==0,"work after capture shutdown");
        check(completes.get()==10&&box.pending()==0,"missing shutdown completions");
        for(int i=0;i<10;i++)result(tasks.get(i),i==4?Outcome.CANCELLED:Outcome.STOPPED);
        result(box.submit(new Job(0)),Outcome.STOPPED);
    }
    private void computeClose(BarrierPool pool,boolean parallel){
        var box=new RegionMailbox<String>(pool,4,32,8);
        var tasks=new ArrayList<RegionTask>();
        var entered=new AtomicIntegerArray(8);
        var handed=new AtomicBoolean();
        var seenWorker=new AtomicBoolean();
        var commit=new AtomicInteger();
        var owner=Thread.currentThread();
        var barrier=new CountDownLatch(1);
        for(int i=0;i<8;i++){
            int id=i;
            tasks.add(box.submit(new Job(i<4?0:256){
                @Override public void compute(){
                    entered.incrementAndGet(id);
                    if(pool.inWorker())seenWorker.set(true);
                    if(id==0){
                        box.close();
                        handed.set(true);
                        barrier.countDown();
                    }else if(id==4){
                        try{
                            if(!barrier.await(3,TimeUnit.SECONDS))throw new AssertionError("clock stalled");
                        }catch(InterruptedException stop){throw new AssertionError(stop);}
                    }
                }
                @Override public boolean commit(){commit.incrementAndGet();return true;}
            }));
        }
        // These do not fit the active wave. Their completions must not run
        // on a pool thread just because that thread noticed shutdown first.
        var pending=box.submit(new Job(7));
        var cancelled=box.submit(new Job(8));
        check(cancelled.cancel(),"cancel queued task");
        var pendingEvents=new ArrayList<String>();
        pending.result().whenComplete((value,error)->pendingEvents.add(Thread.currentThread()==owner?"owner":"worker"));
        cancelled.result().whenComplete((value,error)->pendingEvents.add(Thread.currentThread()==owner?"cancel":"worker"));
        var delivered=new AtomicInteger();
        for(var task:tasks)task.result().whenComplete((r,e)->{
            if(Thread.currentThread()==owner)delivered.incrementAndGet();
        });
        box.drain(parallel);
        check(handed.get()&&entered.get(0)==1,"missing first compute");
        check(seenWorker.get()==parallel,"incorrect worker context");
        // The second lane may have entered its first item concurrently.
        check(entered.get(4)<=(parallel?1:0),"unexpected concurrent job");
        for(int i:new int[]{1,2,3,5,6,7})check(entered.get(i)==0,"calculation after shutdown "+i);
        for(var task:tasks)result(task,Outcome.STOPPED);
        check(delivered.get()==8&&commit.get()==0,"unsafe delivery after close");
        result(pending,Outcome.STOPPED);
        result(cancelled,Outcome.CANCELLED);
        check(box.pending()==0&&pendingEvents.equals(List.of("owner","cancel")),"off-thread queued completions "+pendingEvents);
    }
    private void reentry(BarrierPool pool,boolean parallel){
        try(var box=new RegionMailbox<String>(pool,4,16,4)){
            var order=new ArrayList<String>();
            var followup=new ArrayList<RegionTask>();
            Runnable extra=()->{
                followup.add(box.submit(new Job(7){
                    @Override public boolean commit(){order.add("later");return true;}
                }));
                box.drain(parallel);
            };
            var one=box.submit(new Job(0){
                @Override public RegionMailbox.Location<String> capture(){
                    order.add("capture");extra.run();return super.capture();
                }
                @Override public boolean commit(){order.add("commit");extra.run();return true;}
            });
            one.result().whenComplete((v,e)->{order.add("complete");extra.run();});
            box.drain(parallel);
            result(one,Outcome.COMMITTED);
            check(order.equals(List.of("capture","commit","complete")),"reentered current wave "+order);
            check(box.pending()==3,"deferred work disappeared");
            for(var task:followup)check(!task.result().toCompletableFuture().isDone(),"early completion");
            box.drain(parallel);
            check(order.equals(List.of("capture","commit","complete","later","later","later")),"follow-up order");
            for(var task:followup)result(task,Outcome.COMMITTED);
        }
    }
    private void afterFailure(BarrierPool pool,boolean commitPhase){
        try(var box=new RegionMailbox<String>(pool,4,16,3)){
            var failure=new Error("abort wave");
            var bad=box.submit(new Job(0){
                @Override public RegionMailbox.Location<String> capture(){
                    if(!commitPhase)throw failure;
                    return super.capture();
                }
                @Override public boolean commit(){throw failure;}
            });
            var cancelled=box.submit(new Job(1));
            check(cancelled.cancel(),"cancel before fatal failure");
            var skipped=box.submit(new Job(256));
            var next=box.submit(new Job(2));
            try{
                box.drain(true);
                throw new AssertionError("fatal error suppressed");
            }catch(Error problem){check(problem==failure,"wrong failure");}
            result(cancelled,Outcome.CANCELLED);
            for(var ticket:List.of(bad,skipped)){
                var future=ticket.result().toCompletableFuture();
                check(future.isCompletedExceptionally(),"failed wave left open");
                try{
                    future.join();
                    throw new AssertionError("missing failure");
                }catch(CompletionException ex){check(ex.getCause()==failure,"exception changed");}
            }
            check(box.pending()==1,"next wave lost");
            box.drain(true);
            result(next,Outcome.COMMITTED);
        }
    }
    private void dimensions(BarrierPool pool) {
        try (var box = new RegionMailbox<String>(pool, 4, 32, 32)) {
            var tickets = new ArrayList<RegionTask>();
            var commits = new ArrayList<Integer>();
            var entered = new AtomicIntegerArray(6);
            var inWorker = new AtomicInteger();
            long before = pool.stats().batches();
            for (int i = 0; i < 6; i++) {
                int id = i;
                tickets.add(box.submit(new Job(i) {
                    @Override public RegionMailbox.Location<String> capture() {
                        if (id == 0) return null;
                        String dimension = new String(id == 4 ? "other" : "world");
                        return new RegionMailbox.Location<>(dimension, id == 5 ? Integer.MAX_VALUE : -1, -1);
                    }
                    @Override public void compute() {
                        entered.incrementAndGet(id);
                        if (pool.inWorker()) inWorker.incrementAndGet();
                    }
                    @Override public boolean commit() { commits.add(id); return true; }
                }));
            }
            box.drain(true);
            check(pool.stats().batches() == before + 1, "unexpected number of batches");
            check(box.status().contains("modGroups=3 "), "lost dimension or mixed groups");
            check(inWorker.get() == 5, "parallel visits");
            for (int i = 0; i < 6; i++) {
                check(entered.get(i) == (i == 0 ? 0 : 1), "incorrect visits");
                result(tickets.get(i), i == 0 ? Outcome.UNLOADED : Outcome.COMMITTED);
            }
            check(commits.equals(List.of(1,2,3,4,5)), "cross-dimensional commit order");
        }
    }
    private void cancelledBridge(BarrierPool pool) {
        try (var box = new RegionMailbox<String>(pool, 4, 3, 3)) {
            var owner = Thread.currentThread();
            var tasks = new ArrayList<RegionTask>();
            var events = new ArrayList<String>();
            var entered = new AtomicIntegerArray(3);
            var overlap = new CyclicBarrier(2);
            for (int chunk : new int[]{4, 0, 8}) {
                int id = tasks.size();
                var task = box.submit(new Job(chunk) {
                    @Override public RegionMailbox.Location<String> capture() {
                        events.add("capture" + chunk);
                        if (chunk == 8) check(tasks.get(0).cancel(), "cancel captured bridge");
                        return super.capture();
                    }
                    @Override public void compute() {
                        entered.incrementAndGet(id);
                        if (chunk == 4) return;
                        if (Thread.currentThread() == owner || !pool.inWorker())
                            throw new AssertionError("endpoint computed outside worker pool");
                        try { overlap.await(4, TimeUnit.SECONDS); }
                        catch (Exception e) { throw new AssertionError(e); }
                    }
                    @Override public boolean commit() {
                        events.add(Thread.currentThread() == owner ? "commit" + chunk : "worker");
                        return true;
                    }
                });
                tasks.add(task);
                task.result().whenComplete((r,e) -> events.add(Thread.currentThread() == owner ? "done" + chunk : "worker"));
            }
            box.drain(true);
            for (int i = 0; i < 3; i++) {
                check(entered.get(i) == (i == 0 ? 0 : 1), "unexpected compute count for task " + i);
                result(tasks.get(i), i == 0 ? Outcome.CANCELLED : Outcome.COMMITTED);
            }
            check(events.equals(List.of("capture4", "capture0", "capture8", "done4", "commit0", "done0",
                    "commit8", "done8")), "cancelled bridge delivery order " + events);
        }
    }
    private void direct(BarrierPool pool,boolean parallel,int count,boolean adjacent){
        var hashes=new AtomicInteger();
        Object dimension=new Object(){
            @Override public int hashCode(){hashes.incrementAndGet();return 1;}
        };
        var effects=new ArrayList<Integer>();
        var tickets=new ArrayList<RegionTask>();
        try(var box=new RegionMailbox<Object>(pool,4,32,32)){
            for(int i=0;i<count;i++){
                int id=i;
                tickets.add(box.submit(new RegionMailbox.Work<>(){
                    public RegionMailbox.Location<Object> capture(){
                        effects.add(id);
                        // Center (-1,-1) covers each of its eight touching neighbors.
                        int dx=(id%3+1)%3-1, dz=((id/3)%3+1)%3-1;
                        return new RegionMailbox.Location<>(dimension,adjacent ? 4*dx-1 : id*100,adjacent ? 4*dz-1 : 0);
                    }
                    public void compute(){effects.add(id+count);}
                    public boolean commit(){effects.add(id+count*2);return true;}
                }));
            }
            box.drain(parallel);
            check(hashes.get()==0,"constructed a region plan for serial work");
            check(effects.size()==count*3,"lost serial operation");
            for(int i=0;i<count*3;i++)check(effects.get(i)==i,"capture, compute and commit order");
            for(var task:tickets)result(task,Outcome.COMMITTED);
        }
    }
    int run(){
        try(var pool=new BarrierPool("rf-mail",2,Thread.currentThread().getThreadGroup())){
            for(boolean parallel:new boolean[]{false,true}){
                captureClose(pool,parallel);
                computeClose(pool,parallel);
                reentry(pool,parallel);
            }
            afterFailure(pool,false);
            afterFailure(pool,true);
            dimensions(pool);
            cancelledBridge(pool);
            direct(pool,false,16,false);
            direct(pool,true,1,false);
            direct(pool,true,18,true);
        }
        try(var pool=new BarrierPool("rf-mail-direct",1,Thread.currentThread().getThreadGroup())){
            direct(pool,true,16,false);
        }
        System.out.println("PASS mailbox shutdown during capture and computation, reentry and serial order");
        return checks;
    }
    public static void main(String[] args){System.out.println("checks "+new MailboxLifecycleTest().run());}
}

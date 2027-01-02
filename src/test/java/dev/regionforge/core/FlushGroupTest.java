package dev.regionforge.core;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class FlushGroupTest {
    private int checks;
    private void check(boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("Region write check " + checks);
    }
    int run() throws Exception {
        var owner=Thread.currentThread();
        var group=owner.getThreadGroup();
        try (var pool=new FlushGroup(4,group)) {
            var events=new ArrayList<Integer>();
            var claims=new AtomicInteger();
            var start=new CyclicBarrier(3);
            var busy=new AtomicIntegerArray(3);
            var calls=new AtomicIntegerArray(12);
            var completed=new ArrayList<Throwable>();
            var seen=new CopyOnWriteArrayList<Integer>();
            var jobs=new ArrayList<FlushGroup.Write>();
            for (int i=0;i<12;i++) {
                int serial=i,lane=i%3;
                jobs.add(new FlushGroup.Write(lane,()->{
                    if (claims.get()!=1 || busy.incrementAndGet(lane)!=1) throw new AssertionError("overlap");
                    try {
                        if (serial<3) start.await(5,TimeUnit.SECONDS);
                        calls.incrementAndGet(serial);
                        seen.add(serial);
                        if (serial==4) throw new IOException("simulated disk failure");
                    } finally { busy.decrementAndGet(lane); }
                },error->{
                    check(Thread.currentThread()==owner);
                    check(seen.size()==12);
                    events.add(serial);
                    completed.add(error);
                }));
            }
            check(pool.run(jobs,claims::incrementAndGet));
            check(claims.get()==1);
            for (int i=0;i<12;i++) {
                check(events.get(i)==i);
                check(calls.get(i)==1);
                check(i==4?completed.get(i) instanceof IOException:completed.get(i)==null);
                if (i>=3) check(seen.indexOf(i)>seen.indexOf(i-3));
            }
            check(pool.status().contains("writeErrors=1"));
            check(!pool.healthy());
            check(!pool.run(jobs,claims::incrementAndGet));
            check(claims.get()==1);
        }
        try (var pool=new FlushGroup(2,group)) {
            var count=new AtomicInteger();
            var ok=new FlushGroup.Write(1,count::incrementAndGet,error->count.incrementAndGet());
            var b=new FlushGroup.Write(2,count::incrementAndGet,error->count.incrementAndGet());
            check(!pool.run(List.of(),count::incrementAndGet));
            check(!pool.run(List.of(ok),count::incrementAndGet));
            check(!pool.run(List.of(ok,ok),count::incrementAndGet));
            check(!pool.run(Collections.nCopies(FlushGroup.LIMIT+1,ok),count::incrementAndGet));
            check(count.get()==0);
            boolean refused=false;
            try { pool.run(List.of(ok,b),()->{throw new IllegalArgumentException("not claimed");}); }
            catch (IllegalArgumentException expected) { refused=true; }
            check(refused && count.get()==0 && pool.healthy());
            // Close after admission. A rejected worker submission must still
            // flush the claimed items exactly once before returning.
            check(pool.run(List.of(ok,b),pool::close));
            check(count.get()==4 && !pool.healthy());
            check(!pool.run(List.of(ok,b),count::incrementAndGet));
            check(count.get()==4);
        }
        closeDuringFailure(group);
        saturatedMailbox(group);
        // Different dimension mailboxes may begin a durable synchronization
        // concurrently. A busy group cannot claim a second native queue.
        try (var pool=new FlushGroup(2,group)) {
            var entered=new CountDownLatch(1);
            var release=new CountDownLatch(1);
            var calls=new AtomicInteger();
            var claimed=new AtomicInteger();
            var first=new FlushGroup.Write(1,()->{
                entered.countDown();
                if (!release.await(6,TimeUnit.SECONDS)) throw new AssertionError("late release");
                calls.incrementAndGet();
            },e->{if(e!=null)throw new AssertionError(e);});
            var second=new FlushGroup.Write(2,calls::incrementAndGet,e->{if(e!=null)throw new AssertionError(e);});
            var competing=List.of(second,new FlushGroup.Write(3,calls::incrementAndGet,e->{}));
            var background=Executors.newSingleThreadExecutor();
            try {
                var writing=background.submit(()->pool.run(List.of(first,second),claimed::incrementAndGet));
                check(entered.await(3,TimeUnit.SECONDS));
                boolean accepted;
                try { accepted=pool.run(competing,claimed::incrementAndGet); }
                finally { release.countDown(); }
                check(writing.get(3,TimeUnit.SECONDS));
                check(!accepted);
                check(claimed.get()==1 && calls.get()==2);
                check(pool.run(competing,claimed::incrementAndGet));
                check(claimed.get()==2 && calls.get()==4);
                check(pool.healthy());
            } finally {
                release.countDown();
                background.shutdownNow();
            }
        }
        try (var pool=new FlushGroup(1,group)) {
            var count=new AtomicInteger();
            check(!pool.run(List.of(new FlushGroup.Write(1,count::incrementAndGet,e->{}),
                    new FlushGroup.Write(2,count::incrementAndGet,e->{})),count::incrementAndGet));
            check(count.get()==0);
        }
        try (var pool=new FlushGroup(3,group)) {
            var counter=new AtomicInteger();
            var finished=new AtomicInteger();
            var jobs=new ArrayList<FlushGroup.Write>();
            for (int i=0;i<FlushGroup.LIMIT;i++)
                jobs.add(new FlushGroup.Write(i%9,counter::incrementAndGet,e->finished.incrementAndGet()));
            for (int r=0;r<100;r++) check(pool.run(jobs,()->{}));
            check(counter.get()==100*FlushGroup.LIMIT && finished.get()==counter.get());
            check(pool.healthy() && pool.status().contains("writeErrors=0"));
        }
        // An accepted lane must not depend on an idle helper being replaced.
        // Verify the actual file pool without waiting for a wall-clock timeout.
        try (var pool=new FlushGroup(4,group)) {
            var field=FlushGroup.class.getDeclaredField("workers");
            field.setAccessible(true);
            var workers=(ThreadPoolExecutor)field.get(pool);
            check(workers.getPoolSize()==0 && workers.getCorePoolSize()==3);
            check(!workers.allowsCoreThreadTimeOut() && workers.getMaximumPoolSize()==3);
        }
        // The pool admits lazily. Failure after one helper starts must not
        // abandon the claimed writes or let callbacks outrun that helper.
        for (boolean fatal:new boolean[]{false,true}) launchFailure(fatal);
        // A ThreadFactory may legally refuse by returning null. The executor
        // must not accept a job that can never get a thread.
        try (var pool=new FlushGroup(2,job->null)) {
            var calls=new AtomicInteger();
            var a=new FlushGroup.Write(1,calls::incrementAndGet,e->calls.incrementAndGet());
            var b=new FlushGroup.Write(2,calls::incrementAndGet,e->calls.incrementAndGet());
            check(pool.run(List.of(a,b),()->{}));
            check(calls.get()==4 && !pool.healthy());
        }
        launchFailure(false,true);
        for (boolean fatal:new boolean[]{false,true}) checkedNotifications(group,fatal);
        return checks;
    }
    private void saturatedMailbox(ThreadGroup group) throws Exception {
        // A single mailbox worker cannot start a compensating ForkJoin thread.
        var mailbox=new ForkJoinPool(1,ForkJoinPool.defaultForkJoinWorkerThreadFactory,null,
                false,1,1,1,null,1,TimeUnit.SECONDS);
        try (var pool=new FlushGroup(2,group)) {
            var result=mailbox.submit(()->{
                var owner=Thread.currentThread();
                var finished=new AtomicBoolean();
                var replies=new ArrayList<Integer>();
                var first=new FlushGroup.Write(1,owner::interrupt,error->{
                    check(error==null && finished.get() && Thread.currentThread()==owner);
                    check(owner.isInterrupted());
                    replies.add(1);
                });
                var other=new FlushGroup.Write(2,()->{
                    long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
                    while (owner.getState()!=Thread.State.WAITING) {
                        if (System.nanoTime()-deadline>=0) throw new AssertionError("mailbox did not wait");
                        Thread.sleep(1);
                    }
                    finished.set(true);
                },error->{
                    check(error==null && Thread.currentThread()==owner);
                    replies.add(2);
                });
                try { return pool.run(List.of(first,other),()->{}) && replies.equals(List.of(1,2)); }
                finally { Thread.interrupted(); }
            });
            check(result.get(6,TimeUnit.SECONDS));
            check(pool.available());
        } finally { mailbox.shutdownNow(); }
    }
    private void closeDuringFailure(ThreadGroup group) throws Exception {
        var owner=Thread.currentThread();
        var entered=new CountDownLatch(1);
        var claims=new AtomicInteger();
        var calls=new AtomicIntegerArray(2);
        var replies=new ArrayList<Integer>();
        var failure=new IOException("write failed during shutdown");
        var closer=Executors.newSingleThreadExecutor();
        try (var pool=new FlushGroup(2,group)) {
            var closing=closer.submit(()->{
                if (!entered.await(5,TimeUnit.SECONDS)) throw new AssertionError("writer did not start");
                pool.close();
                return null;
            });
            var first=new FlushGroup.Write(1,()->calls.incrementAndGet(0),error->{
                check(Thread.currentThread()==owner && error==null && pool.status().endsWith("writeErrors=1"));
                replies.add(0);
            });
            var second=new FlushGroup.Write(2,()->{
                if (Thread.currentThread()==owner) throw new AssertionError("missing helper");
                calls.incrementAndGet(1);
                entered.countDown();
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while (pool.healthy() && System.nanoTime()-deadline<0) Thread.sleep(1);
                if (pool.healthy() || closing.isDone()) throw new AssertionError("close missed active write");
                throw failure;
            },error->{
                check(Thread.currentThread()==owner && error==failure);
                replies.add(1);
            });
            var jobs=List.of(first,second);
            check(pool.run(jobs,claims::incrementAndGet));
            closing.get(5,TimeUnit.SECONDS);
            check(replies.equals(List.of(0,1)));
            check(!pool.run(jobs,claims::incrementAndGet));
            check(claims.get()==1 && calls.get(0)==1 && calls.get(1)==1);
        } finally { closer.shutdownNow(); }
    }
    // JVM callbacks can throw a checked exception despite the Java interface.
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void raise(Throwable failure) throws T {
        throw (T)failure;
    }
    private void checkedNotifications(ThreadGroup group,boolean fatal) {
        var owner=Thread.currentThread();
        var claims=new AtomicInteger();
        var counts=new AtomicIntegerArray(4);
        var replies=new ArrayList<Integer>();
        var checked=new IOException("checked notification");
        var severe=new AssertionError("later notification error");
        try (var pool=new FlushGroup(4,group)) {
            var jobs=new ArrayList<FlushGroup.Write>();
            for (int i=0;i<counts.length();i++) {
                int id=i;
                jobs.add(new FlushGroup.Write(id,()->counts.incrementAndGet(id),err->{
                    check(err==null && Thread.currentThread()==owner);
                    for (int j=0;j<counts.length();j++) check(counts.get(j)==1);
                    replies.add(id);
                    if (id==0) raise(checked);
                    if (id==1 && fatal) throw severe;
                    if (id==2) throw new IllegalStateException("later notification failure");
                }));
            }
            Throwable thrown=null;
            try { pool.run(jobs,claims::incrementAndGet); }
            catch (Throwable failure) { thrown=failure; }
            check(fatal ? thrown==severe : thrown instanceof CompletionException && thrown.getCause()==checked);
            check(!pool.healthy() && !pool.run(jobs,claims::incrementAndGet) && claims.get()==1);
            check(replies.equals(List.of(0,1,2,3)));
            for (int i=0;i<counts.length();i++) check(counts.get(i)==1);
        }
    }
    private void launchFailure(boolean fatal) {
        launchFailure(fatal,false);
    }
    private void launchFailure(boolean fatal,boolean checked) {
        var owner=Thread.currentThread();
        var claims=new AtomicInteger();
        var launches=new AtomicInteger();
        var counts=new AtomicIntegerArray(12);
        var replies=new ArrayList<Integer>();
        var ready=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var failure=new AssertionError("simulated thread launch error");
        try (var pool=new FlushGroup(4,job->{
            if (launches.incrementAndGet()==2) {
                if (checked) raise(new IOException("checked worker launch"));
                if (fatal) throw failure;
                throw new IllegalStateException("simulated thread launch failure");
            }
            return new Thread(job);
        })) {
            var jobs=new ArrayList<FlushGroup.Write>();
            for (int i=0;i<counts.length();i++) {
                int id=i;
                jobs.add(new FlushGroup.Write(i%4,()->{
                    if (claims.get()!=1) throw new AssertionError("missing claim");
                    if (id==3) {
                        ready.countDown();
                        if (!release.await(5,TimeUnit.SECONDS)) throw new AssertionError("no inline writes");
                    }
                    if (id==0) {
                        if (!ready.await(5,TimeUnit.SECONDS)) throw new AssertionError("first writer not started");
                        release.countDown();
                    }
                    counts.incrementAndGet(id);
                },err->{
                    check(err==null && Thread.currentThread()==owner);
                    for (int j=0;j<counts.length();j++) check(counts.get(j)==1);
                    replies.add(id);
                }));
            }
            Error thrown=null;
            try { check(pool.run(jobs,claims::incrementAndGet)); }
            catch (Error error) { thrown=error; }
            finally { release.countDown(); }
            check(thrown==(fatal?failure:null));
            check(launches.get()==2 && !pool.healthy() && replies.size()==counts.length());
            for (int i=0;i<counts.length();i++) check(replies.get(i)==i && counts.get(i)==1);
            check(!pool.run(jobs,claims::incrementAndGet) && claims.get()==1);
        }
    }
}

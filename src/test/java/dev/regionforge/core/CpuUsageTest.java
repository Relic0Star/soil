package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class CpuUsageTest {
    private int checks;
    private void check(boolean ok) {
        if (!ok) throw new AssertionError("CPU check "+checks);
        checks++;
    }

    int run() throws Exception {
        var counter=new AtomicLong();
        var calls=new AtomicInteger();
        var cpu=new CpuUsage(()->{calls.incrementAndGet();return counter.get();},
                ()->counter.get()/5,()->counter.get()/2,()->0L,()->-1L,()->0L);
        long second=1_000_000_000L, now=Long.MAX_VALUE-second*3;
        cpu.sample(now);
        check(cpu.describe(5).endsWith("collecting"));
        for(int i=1;i<=125;i++){
            cpu.sample(now+second-1);
            check(calls.get()==i);
            long delta=second*(i%5==0?2:1);
            now+=delta;
            counter.addAndGet(delta*3/2);
            cpu.sample(now);
            String line=cpu.describe(5);
            check(line.contains("jvmCores=1.500 mainCores=0.300 regionCores=0.750"));
            check(line.contains("clockCores=0.000 dimensionCores=na decodeCores=0.000"));
        }
        check(calls.get()==126);
        check(cpu.describe(5).contains("samples=4 elapsedMs=5000"));
        check(cpu.describe(60).contains("samples=50 elapsedMs=60000"));
        counter.set(-1);
        cpu.sample(now+=second);
        check(cpu.describe(5).contains("jvmCores=na"));
        counter.set(0);
        cpu.sample(now+=second);
        for(int i=0;i<5;i++){
            counter.addAndGet(second/4);
            cpu.sample(now+=second);
        }
        check(cpu.describe(5).contains("jvmCores=0.250"));
        check(cpu.describe(60).contains("jvmCores=na"));
        counter.set(9);
        cpu.sample(now+=second);
        check(cpu.describe(5).contains("jvmCores=na"));
        var unsupported=new CpuUsage(()->{throw new UnsupportedOperationException();},()->-1,()->0,()->0,()->0,()->0);
        unsupported.sample(1);unsupported.sample(second+1);
        check(unsupported.describe(5).contains("jvmCores=na mainCores=na regionCores=0.000"));

        // Force two simultaneous workers and then retire them one by one.
        var paid=new ConcurrentHashMap<Long,Long>();
        var counts=new WorkerThreads("cpu-test",Thread.currentThread().getThreadGroup(),id->paid.getOrDefault(id,-1L));
        var started=new CountDownLatch(2);
        var a=new CountDownLatch(1);var b=new CountDownLatch(1);
        Thread ta=counts.newThread(()->stay(started,a,paid,31L));
        Thread tb=counts.newThread(()->stay(started,b,paid,47L));
        check(counts.cpuNanos()==0 && ta.isDaemon() && tb.isDaemon());
        check(ta.getName().equals("cpu-test-1")&&tb.getName().equals("cpu-test-2"));
        check(ta.getContextClassLoader()==Thread.currentThread().getContextClassLoader());
        try {
            ta.start();tb.start();
            check(started.await(3,TimeUnit.SECONDS));
            check(counts.cpuNanos()==78);
            paid.put(ta.getId(),44L);
            a.countDown();ta.join(3000);
            check(!ta.isAlive()&&counts.cpuNanos()==91);
            paid.remove(ta.getId());
            check(counts.cpuNanos()==91);
            paid.put(tb.getId(),51L);
        } finally { a.countDown();b.countDown();ta.join(3000);tb.join(3000); }
        paid.clear();
        check(!tb.isAlive()&&counts.cpuNanos()==95);
        Thread departed=counts.newThread(()->{});
        departed.start();departed.join(3000);
        check(counts.cpuNanos()==-1);
        check(counts.cpuNanos()==95);
        System.out.println("PASS JVM and worker CPU, timer wrap, uneven samples, invalid readings and worker retirement");
        return checks;
    }
    private static void stay(CountDownLatch started,CountDownLatch stop,Map<Long,Long> paid,long amount) {
        paid.put(Thread.currentThread().getId(),amount);
        started.countDown();
        try { stop.await(); }catch(InterruptedException e){throw new AssertionError(e);}
    }
}

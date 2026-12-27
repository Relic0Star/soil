package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Independent reference uses positions and division, not the production
 * per-word loop. Exercises unused padding, same hash and stale snapshots. */
final class PackedSectionTest {
    private final AtomicInteger checks=new AtomicInteger();
    private void check(boolean condition) {
        if (!condition) throw new AssertionError("packed section check "+checks.get());
        checks.incrementAndGet();
    }
    private static int bits(int width) { return width<=16?4:width<=32?5:6; }
    private static long[] pack(int width, int[] ids, Random rng) {
        int b=bits(width), step=64/b;
        long[] data=new long[(ids.length+step-1)/step];
        for(int i=0;i<ids.length;i++) data[i/step]|=(long)ids[i]<<((i%step)*b);
        for(int i=0;i<data.length;i++) {
            int used=Math.min(step,ids.length-i*step)*b;
            if(used<64)data[i]|=(rng.nextLong()<<used);
        }
        return data;
    }
    private void compare(PackedSection plan, int[] ids) {
        var counts=new LinkedHashMap<Integer,Integer>();
        int[] first=new int[64];
        for(int i=0;i<ids.length;i++){
            int id=ids[i];
            if(!counts.containsKey(id))first[id]=i;
            counts.merge(id,1,Integer::sum);
        }
        check(plan!=null && plan.size()==counts.size());
        int index=0;
        for(var entry:counts.entrySet()) {
            int id=entry.getKey();
            check(plan.key(index++)==id && plan.count(id)==entry.getValue() && plan.first(id)==first[id]);
        }
    }
    int run() throws Exception {
        var rng=new Random(7142209);
        var cache=new PackedSection.Cache(32);
        for(int width=2;width<=64;width++){
            for(int trial=0;trial<13;trial++) {
                int[] ids=new int[4096];
                for(int i=0;i<ids.length;i++)ids[i]=trial==0?0:rng.nextInt(width);
                long[] raw=pack(width,ids,rng),source=raw.clone();
                check(cache.offer(width,source));
                source[0]^=1;
                var prepared=cache.lookup(bits(width),raw);
                compare(prepared,ids);
                check(cache.lookup(bits(width),source)==null);
                check(cache.lookup(bits(width)+1,raw)==null);
                check(cache.offer(width,raw) && cache.lookup(bits(width),raw)==prepared);
            }
        }
        var only=new PackedSection.Cache(1);
        long[] a=new long[256],b=new long[256];
        a[0]=1;b[0]=1L<<32;
        check(Arrays.hashCode(a)==Arrays.hashCode(b));
        check(only.offer(2,a) && only.lookup(4,b)==null);
        var prior=only.lookup(4,a);
        check(only.offer(2,b)&&only.lookup(4,a)==null&&prior.first(1)==0&&only.lookup(4,b).first(1)==8);
        check(!only.offer(0,a)&&!only.offer(1,a)&&!only.offer(65,b)&&!only.offer(65536,b));
        check(!only.offer(2,new long[0])&&!only.offer(32,new long[343])&&!only.offer(8,new long[255]));
        var invalid=new long[256];invalid[255]=15L<<60;
        check(!only.offer(2,invalid));
        check(only.offer(16,invalid)&&!only.offer(2,invalid));
        var start=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(4);
        try {
            var work=new ArrayList<Future<?>>();
            for(int index=0;index<4;index++){
                final int id=index;
                work.add(pool.submit(()->{
                    start.await();
                    for(int i=0;i<2500;i++){
                        boolean left=((i+id)&1)==0;
                        long[] raw=left?a:b;
                        if(!only.offer(2,raw))throw new AssertionError();
                        var plan=only.lookup(4,raw);
                        check(plan==null || (plan.count(0)==4095 && plan.count(1)==1 && plan.first(1)==(left?0:8)));
                    }
                    return null;
                }));
            }
            start.countDown();
            for(var future:work)future.get(20,TimeUnit.SECONDS);
        } finally { pool.shutdownNow(); }
        System.out.println("PASS 819 packed sections, padding, exact lookup after collisions and 10000 concurrent probes");
        return checks.get();
    }
}

import dev.regionforge.runtime.SectionCounters;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.util.*;
import java.util.concurrent.*;

/** JDK 17, the Forge distribution's fastutil JAR and the built mod.
 * Exercise the exact addTo / entry-set sequence of Forge 47.4.32. */
public final class SectionCountCheck {
    private static final int[] WIDTHS = { 2, 4, 8, 16, 24, 32, 63, 64, 65, 128, 256, 262144 };
    private static final int[][] fixtures = new int[256][4096];
    private static volatile int sink;

    static {
        var rng = new SplittableRandom(31761);
        for(int j=0;j<fixtures.length;j++) {
            int[] row=fixtures[j];
            int width=WIDTHS[j%WIDTHS.length];
            for (int i=0;i<row.length;i++) row[i]=rng.nextInt(100)<67 ? 0 : rng.nextInt(width);
            if (j%16==0) row[row.length-1]=Integer.MAX_VALUE;
            if (j%16==1) row[row.length-1]=Integer.MIN_VALUE;
        }
    }

    private static void require(boolean ok) { if(!ok) throw new AssertionError(); }

    private static void compare(SectionCounters stats,int[] data,int split) {
        var ref=new Int2IntOpenHashMap();
        var table=stats.table();
        for (int i=0;i<data.length;i++) {
            int increment=i==split ? -3 : 1;
            require(ref.addTo(data[i],increment)==table.addTo(data[i],increment));
        }
        for(int pass=0;pass<2;pass++) {
            var expected=ref.int2IntEntrySet().iterator();
            var actual=table.int2IntEntrySet().iterator();
            while(expected.hasNext()) {
                require(actual.hasNext());
                var a=actual.next();
                var b=expected.next();
                require(a.getIntKey()==b.getIntKey() && a.getIntValue()==b.getIntValue());
            }
            require(!actual.hasNext() && ref.size()==table.size());
        }
    }

    private static void correctness() throws Exception {
        var counters=new SectionCounters();
        var start=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(4);
        try {
            var checks=new ArrayList<Future<?>>();
            for(int i=0;i<4;i++) {
                checks.add(pool.submit(()->{
                    start.await();
                    for(int[] row:fixtures) compare(counters,row,-1);
                    return null;
                }));
            }
            start.countDown();
            for(var job:checks) job.get(30,TimeUnit.SECONDS);
        } finally { pool.shutdownNow(); }
        require(counters.status(true).contains("paletteChecked=128 ") && counters.healthy());
        for(int[] row:fixtures) {
            compare(counters,row,-1);
            compare(counters,row,2711);
            compare(counters,Arrays.copyOf(row,91),-1);
        }
        compare(counters,new int[0],-1);
        compare(counters,new int[]{63,32,2,0,16,64,0,63,2,255,7},-1);
        System.out.println("PASS 1794 table comparisons, per-add return values, iteration order and repeat reads");
        System.out.println(counters.status(true));
    }

    private static long batch(SectionCounters stats,int rounds) {
        int sum=0;
        long before=System.nanoTime();
        for (int i=0;i<rounds;i++) {
            int[] data=fixtures[i%fixtures.length];
            var map=stats==null?new Int2IntOpenHashMap():stats.table();
            for(int id:data) map.addTo(id,1);
            for(var entry:map.int2IntEntrySet()) sum+=entry.getIntValue()*(entry.getIntKey()+1);
        }
        sink=sum;
        return System.nanoTime()-before;
    }

    public static void main(String[] args) throws Exception {
        correctness();
        if (args.length==0) return;
        if (!Arrays.equals(args,new String[]{"--timings"})) throw new IllegalArgumentException("Expected --timings");
        var stats=new SectionCounters();
        for(int i=0;i<6;i++)batch((i&1)==0?null:stats,1024);
        var original=new double[8];var candidate=new double[8];
        final int n=4096;
        for(int i=0;i<8;i++) {
            if((i&1)==0) {
                original[i]=batch(null,n)/(double)n;
                candidate[i]=batch(stats,n)/(double)n;
            } else {
                candidate[i]=batch(stats,n)/(double)n;
                original[i]=batch(null,n)/(double)n;
            }
        }
        Arrays.sort(original);Arrays.sort(candidate);
        System.out.printf(Locale.ROOT,"mixed table only, median ns per 4096 ids, original %.1f, candidate %.1f%n",
                (original[3]+original[4])/2,(candidate[3]+candidate[4])/2);
    }
}

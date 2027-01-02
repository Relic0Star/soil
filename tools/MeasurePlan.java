import dev.regionforge.core.RegionPlan;

import java.lang.management.ManagementFactory;
import java.util.*;

/** Standalone JDK 17 benchmark. Run the same source against each version's
 * independently compiled test classes, on an otherwise idle machine. */
public final class MeasurePlan {
    private static volatile Object result;
    private static final int ROUNDS=17;
    private record Point(int x,int z,int weight,Integer id) {}

    private static Point[] workload(String scene) {
        int n=switch(scene){
            case "line" -> 8;
            case "dense" -> 640;
            case "random" -> 220;
            default -> 160;
        };
        var points=new Point[n];
        var random=new Random(48);
        for(int i=0;i<n;i++){
            int lane=random.nextInt(8),x,z;
            switch(scene){
                case "diagonal" -> { x=i*19; z=x; }
                case "cluster" -> { x=random.nextInt(8); z=random.nextInt(8); }
                case "line" -> { x=i*9-199; z=2; }
                case "split" -> { x=(i/20)*48-200; z=random.nextInt(-4,5); }
                case "random" -> { x=random.nextInt(-6000,6001); z=random.nextInt(-6000,6001); }
                default -> { x=(lane%4)*48+random.nextInt(-4,5); z=(lane/4)*48+random.nextInt(-4,5); }
            }
            points[i]=new Point(x,z,random.nextInt(1,5),i);
        }
        return points;
    }

    private static List<RegionPlan.Group<Integer>> plan(Point[] input) {
        var plan=new RegionPlan<Integer>(8);
        for(var p:input)plan.add(p.x,p.z,p.weight,p.id);
        return plan.seal();
    }

    private static void run(String scene,com.sun.management.ThreadMXBean bean,boolean print) {
        Point[] points=workload(scene);
        var sample=plan(points);
        long weight=Arrays.stream(points).mapToLong(Point::weight).sum();
        if(sample.stream().mapToLong(RegionPlan.Group::weight).sum()!=weight
                || sample.stream().mapToInt(g->g.items().size()).sum()!=points.length)
            throw new AssertionError("Lost work in "+scene);
        int repetitions=Math.max(100,38000/points.length);
        double[] time=new double[ROUNDS],bytes=new double[ROUNDS];
        for(int i=-12;i<ROUNDS;i++){
            long allocated=bean.getCurrentThreadAllocatedBytes(),begin=System.nanoTime();
            for(int iteration=0;iteration<repetitions;iteration++)result=plan(points);
            long elapsed=System.nanoTime()-begin,delta=bean.getCurrentThreadAllocatedBytes()-allocated;
            if(i<0)continue;
            time[i]=(double)elapsed/repetitions;
            bytes[i]=(double)delta/repetitions;
        }
        Arrays.sort(time);
        Arrays.sort(bytes);
        if(print)System.out.printf(Locale.ROOT,"%s %d %d %d %d %.1f %.0f%n",scene,points.length,
                sample.size(),weight,sample.hashCode(),time[ROUNDS/2],bytes[ROUNDS/2]);
    }

    public static void main(String[] args) {
        if(!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean)
                || !bean.isThreadAllocatedMemorySupported())throw new IllegalStateException("Thread allocation metrics unavailable");
        if(!bean.isThreadAllocatedMemoryEnabled())bean.setThreadAllocatedMemoryEnabled(true);
        System.out.println("scenario items groups weight fingerprint ns/plan bytes/plan");
        for(int pass=0;pass<2;pass++)
            for(String scene:List.of("village","split","cluster","line","dense","diagonal","random"))
                run(scene,bean,pass==1);
    }
}

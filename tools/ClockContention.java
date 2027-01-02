import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox.Location;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** No game classes. Hold one cell through forty deadlines of a distant cell.
 * The eight adjacent cells must stay at zero and then finish exactly once. */
public final class ClockContention {
    private static void until(BooleanSupplier complete) throws InterruptedException {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while(!complete.getAsBoolean()) {
            if(System.nanoTime()>end)throw new AssertionError("clock deadline");
            Thread.sleep(2);
        }
    }
    public static void main(String[] args) throws Exception {
        var gate=new CountDownLatch(1);
        var here=new CountDownLatch(1);
        try(var pool=new IndependentRegions<String>(4,1,64,32,Thread.currentThread().getThreadGroup())){
            var near=new ArrayList<IndependentRegions<String>.Resident<Integer>>();
            try {
                pool.simulate(new Location<>("w",0,0),0,n->{
                    here.countDown();
                    try {if(!gate.await(15,TimeUnit.SECONDS))throw new AssertionError("missing release");}
                    catch(InterruptedException e){throw new AssertionError(e);}
                    return n+1;
                },1).orElseThrow();
                if(!here.await(2,TimeUnit.SECONDS))throw new AssertionError("missing blocker");
                for(int x=-1;x<=1;x++)for(int z=-1;z<=1;z++)if(x!=0||z!=0)
                    near.add(pool.simulate(new Location<>("w",x,z),0,n->n+1,1).orElseThrow());
                until(()->pool.stats().conflicts()>=8);
                long t0=System.nanoTime(),c0=pool.cpuNanos();
                var far=pool.simulate(new Location<>("w",8,0),0,n->n+1,40).orElseThrow();
                until(()->!far.snapshot().attached());
                long c1=pool.cpuNanos(),t1=System.nanoTime(),blocked=pool.stats().conflicts();
                if(c0<0||c1<c0||far.snapshot().value()!=40)throw new AssertionError("incomplete sample");
                for(var job:near)if(job.snapshot().ticks()!=0)throw new AssertionError("overlap");
                gate.countDown();
                until(()->pool.stats().cells()==0);
                for(var job:near)if(job.snapshot().ticks()!=1||job.snapshot().value()!=1)throw new AssertionError("lost tick");
                if(pool.residents().ticks()!=49||pool.residents().failed()!=0)throw new AssertionError("step loss");
                System.out.printf(java.util.Locale.ROOT,"neighbors=8 far=40 steps=49 registrations=%d wallMs=%.3f workerCpuMs=%.3f%n",
                        blocked,(t1-t0)/1e6,(c1-c0)/1e6);
            } finally {gate.countDown();}
        }
    }
}

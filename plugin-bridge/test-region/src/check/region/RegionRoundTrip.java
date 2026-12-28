package check.region;

import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.*;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Test instrumentation only. Two already-loaded, non-adjacent cells must overlap
 * and an owner tick must advance while both workers are active. Production jobs
 * should never use a rendezvous or wait for another worker.
 */
@Mod("soilregioncheck")
public final class RegionRoundTrip {
    private static final class Probe {
        final CountDownLatch nextTick=new CountDownLatch(1);
        final AtomicInteger entered=new AtomicInteger();
        final long owner=Thread.currentThread().getId();
        int ownerTicks;
    }
    private record Input(Probe probe,int terms) {}
    private record Part(long thread,long sum) {}
    private Probe active;
    public RegionRoundTrip() { MinecraftForge.EVENT_BUS.register(this); }

    @SubscribeEvent public void starting(ServerStartingEvent event) {
        var server=event.getServer();
        var port=Soil.mod("soilregioncheck");
        port.listenAsync("sum",(sender,bytes)->{
            if (!server.isSameThread() || !sender.equals("plugin:soilinterop") ||
                    !new String(bytes,StandardCharsets.UTF_8).equals("go"))
                throw new IllegalArgumentException("unexpected request");
            if (active!=null) throw new IllegalStateException("probe already running");
            var probe=new Probe();
            active=probe;
            var first=submit(server,probe,0,300000);
            var second=submit(server,probe,32,350000);
            return first.thenCombine(second,(a,b)->{
                if (!server.isSameThread() || a.thread()==b.thread() || probe.ownerTicks<1)
                    throw new AssertionError("expected overlapping work and a live owner");
                long sum=a.sum()+b.sum();
                if (sum!=106250325000L) throw new AssertionError("wrong sum "+sum);
                return ("workers=2 overlap=true ownerTick=true sum="+sum).getBytes(StandardCharsets.UTF_8);
            }).whenComplete((value,error)->server.execute(()->{if(active==probe) active=null;}));
        });
    }
    private static CompletableFuture<Part> submit(MinecraftServer server,Probe probe,int x,int terms) {
        var value=new CompletableFuture<Part>();
        var pos=new BlockPos(x<<4,82,0);
        var expected=x==0 ? Blocks.STONE : Blocks.GOLD_BLOCK;
        var task=RegionScheduler.submitIndependent(server,Level.OVERWORLD,x,0,level->{
            if (!server.isSameThread() || !level.getBlockState(pos).is(expected))
                throw new AssertionError("owner snapshot");
            return new Input(probe,terms);
        },RegionRoundTrip::calculate,(level,part)->{
            if (!server.isSameThread() || !level.getBlockState(pos).is(expected))
                throw new AssertionError("owner commit");
            value.complete(part);
        });
        task.result().whenComplete((outcome,failure)->{
            if (failure!=null) value.completeExceptionally(failure);
            else if (outcome!=RegionTask.Outcome.COMMITTED)
                value.completeExceptionally(new IllegalStateException("region task "+outcome));
        });
        return value;
    }
    private static Part calculate(Input snapshot) {
        var probe=snapshot.probe();
        var thread=Thread.currentThread();
        if (thread.getId()==probe.owner || !thread.getName().startsWith("RegionForge-Clock"))
            throw new AssertionError("not an independent region worker");
        probe.entered.incrementAndGet();
        try {
            if (!probe.nextTick.await(4,TimeUnit.SECONDS)) throw new AssertionError("workers did not overlap on an owner tick");
        } catch(InterruptedException ex) {
            thread.interrupt();
            throw new IllegalStateException(ex);
        }
        long sum=0;
        for(int i=1;i<=snapshot.terms();i++) sum+=i;
        return new Part(thread.getId(),sum);
    }
    @SubscribeEvent public void tick(TickEvent.ServerTickEvent event) {
        if (event.phase==TickEvent.Phase.START && active!=null && active.entered.get()==2) {
            active.ownerTicks++;
            active.nextTick.countDown();
        }
    }
    @SubscribeEvent public void stopped(ServerStoppedEvent event) { active=null; }
}

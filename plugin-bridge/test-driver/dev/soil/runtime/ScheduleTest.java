package dev.soil.runtime;

import dev.soil.api.Soil;
import dev.soil.contract.QuietShutdown;
import dev.soil.contract.QuietShutdown.State;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;

/** Exercise the real plugin loader, thread handoffs and cancellation, without wall clock tick sleeps. */
final class ScheduleTest {
    private static boolean rejected(Runnable run) {
        try { run.run(); return false; }
        catch(IllegalPluginAccessException|IllegalStateException expected) { return true; }
    }
    private static void quietShutdown(BridgeTest h) {
        var stop=new QuietShutdown();
        long second=TimeUnit.SECONDS.toNanos(1);
        h.require(!stop.waiting() && !stop.cancel() && stop.step(0,0,0,true,true)==State.IDLE,"shutdown starts idle");
        h.require(stop.begin(100,second,7) && stop.waiting() && !stop.begin(120,2*second,8),
                "duplicate start cannot replace the original quiet period");
        h.require(stop.step(159,4*second,7,true,true)==State.WAITING,"three seconds alone are insufficient");
        h.require(stop.step(160,4*second,7,true,true)==State.READY && !stop.waiting() &&
                stop.step(161,4*second,7,true,true)==State.IDLE,"ready exactly once at both thresholds");

        h.require(stop.begin(200,5*second,8) && stop.step(260,8*second-1,8,true,true)==State.WAITING,
                "sixty ticks alone are insufficient");
        h.require(stop.step(261,8*second,8,true,false)==State.WAITING && stop.waiting() &&
                stop.step(262,8*second+1,8,true,true)==State.READY,"busy queue delays shutdown without restarting the wait");
        h.require(stop.begin(300,9*second,8) && stop.cancel() && !stop.cancel() &&
                stop.step(360,12*second,8,true,true)==State.IDLE,"manual cancellation disarms the request");
        h.require(stop.begin(400,13*second,8) && stop.step(460,16*second,9,true,true)==State.CANCELLED &&
                !stop.waiting(),"login activity cancels even if the player already left");
        h.require(stop.begin(500,17*second,9) && stop.step(501,17*second,9,false,false)==State.CANCELLED &&
                !stop.waiting(),"an occupied server cancels immediately");
        h.require(stop.begin(600,18*second,9) && stop.step(1499,63*second-1,9,true,false)==State.WAITING &&
                stop.step(1500,63*second,9,true,true)==State.EXPIRED &&
                stop.step(1501,64*second,9,true,true)==State.IDLE,"deadline wins even if the queue just drained");
        h.require(stop.begin(1600,65*second,9) && stop.step(1601,111*second,9,true,false)==State.EXPIRED,
                "a stalled server with pending work still expires on elapsed time");

        long tick=Long.MAX_VALUE-30,clock=Long.MAX_VALUE-second;
        h.require(stop.begin(tick,clock,10) && stop.step(tick+60,clock+3*second-1,10,true,true)==State.WAITING &&
                stop.step(tick+61,clock+3*second,10,true,true)==State.READY,"elapsed ticks and time survive signed wraparound");
        var attempts=new AtomicInteger();
        java.util.function.BooleanSupplier reserve=()->attempts.incrementAndGet()==2;
        h.require(stop.begin(0,0,11) && stop.step(59,3*second,11,true,reserve)==State.WAITING &&
                stop.step(60,3*second-1,11,true,reserve)==State.WAITING && attempts.get()==0,
                "the quiet period never freezes worker submissions prematurely");
        h.require(stop.step(61,3*second,11,true,reserve)==State.WAITING &&
                stop.step(62,4*second,11,true,reserve)==State.READY &&
                stop.step(63,5*second,11,true,reserve)==State.IDLE && attempts.get()==2,
                "reserve only once after a busy final queue check");
        h.require(stop.begin(0,0,11) && stop.step(61,3*second,12,true,reserve)==State.CANCELLED &&
                stop.begin(0,0,12) && stop.step(900,45*second,12,true,reserve)==State.EXPIRED && attempts.get()==2,
                "neither login cancellation nor expiry may close the channel queue");
    }
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]),root=Files.createTempDirectory(out,"schedules-");
        Files.createDirectory(root.resolve("plugins"));
        Files.copy(out.resolve("test-bukkit.jar"),root.resolve("plugins/welcome.jar"));
        var h=new BridgeTest(root);
        quietShutdown(h);
        var b=new PluginRuntime();
        var release=new CountDownLatch(1);
        try {
            b.start(h);
            var plugin=b.getPlugin("SoilWelcome");
            var scheduler=Bukkit.getScheduler();
            var loaded=scheduler.getMainThreadExecutor(plugin);
            h.require(rejected(()->loaded.execute(()->{})),"a loaded plugin cannot run work until enabled");
            b.ready();
            var endpoint=Soil.plugin(plugin);
            var submitted=new CompletableFuture<Boolean>();
            loaded.execute(()->submitted.complete(h.primary()));
            var global=Bukkit.getGlobalRegionScheduler();
            var region=Bukkit.getRegionScheduler();
            var world=Bukkit.getWorld("world");
            var first=Bukkit.getPlayer(h.user);
            var entity=first.getScheduler();
            var threadLoader=Thread.currentThread().getContextClassLoader();
            var order=new ArrayList<String>();
            var cancelled=new AtomicReference<BukkitTask>();
            scheduler.runTask(plugin,()->{
                if (!h.primary() || Thread.currentThread().getContextClassLoader()!=plugin.getClass().getClassLoader())
                    throw new AssertionError("owner or context loader");
                order.add("first");
                cancelled.get().cancel();
                scheduler.runTask(plugin,()->order.add("nested"));
            });
            cancelled.set(scheduler.runTask(plugin,()->order.add("should not run")));
            global.run(plugin,t->order.add("global"));
            region.run(plugin,world,-5,3,t->order.add("region"));
            entity.run(plugin,t->order.add("entity"),null);
            h.require(order.isEmpty(),"no inline scheduling");
            h.cycle(b);
            h.require(order.equals(List.of("first","global","region","entity")),"batch, order and cancellation "+order);
            h.require(cancelled.get().isCancelled() && !scheduler.isQueued(cancelled.get().getTaskId()),"cancel state");
            h.require(threadLoader==Thread.currentThread().getContextClassLoader(),"restore context loader");
            h.cycle(b);
            h.require(order.get(4).equals("nested") && order.size()==5,"next tick nested task");

            var count=new AtomicInteger();
            var repeated=global.runAtFixedRate(plugin,t->{
                if (count.incrementAndGet()==2) t.cancel();
            },1,2);
            h.cycle(b);h.cycle(b);
            h.require(count.get()==1 && repeated.isRepeatingTask(),"tick period");
            h.cycle(b);h.cycle(b);h.cycle(b);
            h.require(count.get()==2 && repeated.isCancelled(),"stop repeat inside callback");

            var started=new CountDownLatch(1);
            var async=new CompletableFuture<Boolean>();
            var finished=new CompletableFuture<Boolean>();
            var worker=scheduler.runTaskAsynchronously(plugin,()->{
                async.complete(!Bukkit.isPrimaryThread() &&
                        Thread.currentThread().getContextClassLoader()==plugin.getClass().getClassLoader() &&
                        rejected(()->world.getBlockAt(1,2,3)));
                started.countDown();
                try { finished.complete(release.await(5,TimeUnit.SECONDS)); }
                catch(InterruptedException ex) { finished.completeExceptionally(ex); }
            });
            h.cycle(b);
            h.require(started.await(5,TimeUnit.SECONDS) && async.get(1,TimeUnit.SECONDS),"worker, loader and world guard");
            h.require(scheduler.getActiveWorkers().stream().anyMatch(w->w.getTaskId()==worker.getTaskId() &&
                    w.getOwner()==plugin && w.getThread()!=h.owner),"active worker identity");
            release.countDown();
            h.require(finished.get(5,TimeUnit.SECONDS),"worker finish");
            var realtime=new CompletableFuture<Boolean>();
            Bukkit.getAsyncScheduler().runNow(plugin,t->realtime.complete(!Bukkit.isPrimaryThread()));
            h.require(realtime.get(5,TimeUnit.SECONDS),"real time task without heartbeat");
            var fromWorker=CompletableFuture.supplyAsync(()->scheduler.callSyncMethod(plugin,h::primary)).get(5,TimeUnit.SECONDS);
            h.require(!fromWorker.isDone(),"handoff pending");
            h.cycle(b);
            h.require(fromWorker.get(1,TimeUnit.SECONDS),"handoff runs on owner");

            try (var isolated=new Scheduler()) {
                isolated.enable(plugin);
                var discarded=isolated.callSyncMethod(plugin,h::primary);
                h.require(isolated.getPendingTasks().size()==1 && discarded.cancel(false) &&
                        discarded.isCancelled() && discarded.isDone() && !discarded.cancel(true) &&
                        isolated.getPendingTasks().isEmpty(),"cancelled handoff leaves the queue immediately");
            }
            var current=new AtomicReference<Future<Boolean>>();
            var running=scheduler.callSyncMethod(plugin,()->{
                var attempt=CompletableFuture.supplyAsync(()->current.get().cancel(true));
                return !attempt.get(5,TimeUnit.SECONDS) && h.primary() && !Thread.currentThread().isInterrupted();
            });
            current.set(running);
            h.require(!(running instanceof Runnable),"only the scheduler can invoke a handoff");
            h.cycle(b);
            h.require(running.get(1,TimeUnit.SECONDS) && !running.cancel(true),"no interrupt of a running owner callback");

            var retired=new AtomicInteger();
            var old=entity.runDelayed(plugin,t->order.add("stale"),retired::incrementAndGet,3);
            var removed=entity.runDelayed(plugin,t->order.add("cancelled"),retired::incrementAndGet,2);
            removed.cancel();
            b.quit(h.user);
            h.require(retired.get()==1 && old.isCancelled() && !first.isOnline(),"logout retires only live jobs");
            h.require(!entity.execute(plugin,()->{},null,1) && entity.run(plugin,t->{},null)==null,"closed player scheduler");
            var next=Bukkit.getPlayer(h.user);
            h.require(first!=next && next.isOnline(),"new login, different session");
            next.getScheduler().execute(plugin,()->order.add("new"),null,1);
            h.cycle(b);h.cycle(b);h.cycle(b);
            h.require(order.size()==6 && order.get(5).equals("new") && retired.get()==1,"no stale work after reconnect");

            var syncResult=scheduler.callSyncMethod(plugin,h::primary);
            var oldExecutor=scheduler.getMainThreadExecutor(plugin);
            h.require(submitted.get(1,TimeUnit.SECONDS),"a pre-enable executor works after the first enable");
            var longJob=Bukkit.getAsyncScheduler().runDelayed(plugin,t->order.add("late"),1,TimeUnit.DAYS);
            var later=global.run(plugin,t->order.add("late"));
            h.require(!(later instanceof Runnable),"scheduled handles cannot invoke owner callbacks");
            var query=endpoint.hasPermissionAsync(h.user,"soil.welcome");
            b.disablePlugin(plugin);
            h.require(syncResult.isCancelled() && longJob.isCancelled() && later.isCancelled() && query.isCancelled(),"disable cancels pending work");
            h.require(rejected(()->scheduler.runTask(plugin,()->{})) && rejected(()->endpoint.hasPermission(h.user,"soil.welcome")),"no use after disable");
            h.require(rejected(()->scheduler.getMainThreadExecutor(plugin)),"cannot acquire an executor during disable");
            b.enablePlugin(plugin);
            h.require(rejected(()->oldExecutor.execute(()->order.add("stale"))),"executor revoked across re-enable");
            h.require(rejected(()->loaded.execute(()->order.add("stale"))),"pre-enable handle cannot cross a disable");
            var fresh=new CompletableFuture<Boolean>();
            scheduler.getMainThreadExecutor(plugin).execute(()->fresh.complete(h.primary()));
            h.require(!fresh.isDone(),"new executor waits for the owner tick");
            var again=Soil.plugin(plugin);
            h.require(again!=endpoint && endpoint.hasPermissionAsync(h.user,"soil.welcome").isCompletedExceptionally(),
                    "old connection remains revoked after re-enable");
            h.cycle(b);
            h.require(fresh.get(1,TimeUnit.SECONDS),"new executor runs on the owner");
            h.require(order.size()==6 && again.hasPermission(h.user,"soil.welcome"),"only new connection active");
        } finally {
            release.countDown();
            b.close();
        }
        h.require(!Soil.available(),"API detached");
        System.out.println("PASS "+h.checks+" scheduling, session and cancellation checks");
    }
}

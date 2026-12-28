package dev.soil.runtime;

import dev.soil.api.Soil;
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
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]),root=Files.createTempDirectory(out,"schedules-");
        Files.createDirectory(root.resolve("plugins"));
        Files.copy(out.resolve("test-bukkit.jar"),root.resolve("plugins/welcome.jar"));
        var h=new BridgeTest(root);
        var b=new PluginRuntime();
        var release=new CountDownLatch(1);
        try {
            b.start(h);
            b.ready();
            var plugin=b.getPlugin("SoilWelcome");
            var endpoint=Soil.plugin(plugin);
            var scheduler=Bukkit.getScheduler();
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
            var longJob=Bukkit.getAsyncScheduler().runDelayed(plugin,t->order.add("late"),1,TimeUnit.DAYS);
            var later=global.run(plugin,t->order.add("late"));
            var query=endpoint.hasPermissionAsync(h.user,"soil.welcome");
            b.disablePlugin(plugin);
            h.require(syncResult.isCancelled() && longJob.isCancelled() && later.isCancelled() && query.isCancelled(),"disable cancels pending work");
            h.require(rejected(()->scheduler.runTask(plugin,()->{})) && rejected(()->endpoint.hasPermission(h.user,"soil.welcome")),"no use after disable");
            b.enablePlugin(plugin);
            var again=Soil.plugin(plugin);
            h.require(again!=endpoint && endpoint.hasPermissionAsync(h.user,"soil.welcome").isCompletedExceptionally(),
                    "old connection remains revoked after re-enable");
            h.cycle(b);
            h.require(order.size()==6 && again.hasPermission(h.user,"soil.welcome"),"only new connection active");
        } finally {
            release.countDown();
            b.close();
        }
        h.require(!Soil.available(),"API detached");
        System.out.println("PASS "+h.checks+" scheduling, session and cancellation checks");
    }
}

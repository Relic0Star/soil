package dev.soil.runtime;

import dev.soil.api.Soil;
import dev.soil.contract.Bridge.Abilities;
import dev.soil.contract.Bridge.EntityInfo;
import dev.soil.contract.QuietShutdown;
import dev.soil.contract.QuietShutdown.State;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.bukkit.Bukkit;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;

/** Exercise the real plugin loader, thread handoffs and cancellation, without wall clock tick sleeps. */
final class ScheduleTest {
    private static boolean rejected(Runnable run) {
        try { run.run(); return false; }
        catch(IllegalPluginAccessException|IllegalStateException expected) { return true; }
    }
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> Thread failStart(Throwable failure) throws E { throw (E)failure; }

    private static void checkUpdateReject(BridgeTest h,org.bukkit.plugin.Plugin plugin) throws Exception {
        for (var marker : List.of(new RejectedExecutionException("synthetic spare rejection"),
                                  new InternalError("synthetic spare start failure"),
                                  new java.io.IOException("synthetic checked spare failure"))) {
            try (var scheduler=new Scheduler()) {
                scheduler.enable(plugin);
                var field=Scheduler.class.getDeclaredField("workers");
                field.setAccessible(true);
                var pool=(ScheduledThreadPoolExecutor)field.get(scheduler);
                int base=pool.getCorePoolSize();
                var factory=pool.getThreadFactory();
                var occupied=new CountDownLatch(base);
                var attempt=new CountDownLatch(1);
                var release=new CountDownLatch(1);
                var blockers=new ArrayList<Future<Boolean>>();
                var upstream=new CompletableFuture<String>();
                var observed=new CompletableFuture<Throwable>();
                var queued=new CompletableFuture<Boolean>();
                var retry=new CompletableFuture<String>();
                var result=new CompletableFuture<Object>();
                var spare=new CompletableFuture<Boolean>();
                try {
                    for (int i=1;i<base;i++) blockers.add(pool.submit(()->{
                        occupied.countDown();
                        return release.await(30,TimeUnit.SECONDS);
                    }));
                    scheduler.runTaskAsynchronously(plugin,()->{
                        occupied.countDown();
                        try {
                            if (!attempt.await(5,TimeUnit.SECONDS)) throw new AssertionError("missing spare attempt");
                            Scheduler.awaitUpdate(upstream);
                            observed.complete(null);
                        } catch (Throwable failure) { observed.complete(failure); }
                    });
                    scheduler.heartbeat();
                    h.require(occupied.await(5,TimeUnit.SECONDS) && pool.getMaximumPoolSize()==base,
                            "all baseline workers must be occupied before the update wait");
                    var waiting=scheduler.runTaskAsynchronously(plugin,()->queued.complete(!h.primary()));
                    scheduler.heartbeat();
                    h.require(pool.getQueue().size()==1 && scheduler.isQueued(waiting.getTaskId()) && !queued.isDone(),
                            "one real plugin job must be queued when setCorePoolSize starts the spare");
                    pool.setThreadFactory(r->failStart(marker));
                    attempt.countDown();
                    var failure=observed.get(5,TimeUnit.SECONDS);
                    pool.setThreadFactory(factory);
                    h.require(failure==marker && !upstream.isDone(),"preserve the creation failure and upstream request");
                    h.require(queued.get(5,TimeUnit.SECONDS) && !waiting.isCancelled(),"do not lose the queued plugin job");
                    h.require(pool.getCorePoolSize()==base && pool.getMaximumPoolSize()==base,
                            "failed compensation must restore both limits before the next wait");

                    // Keep base-1 workers occupied. Only successful compensation can run the
                    // second job while the first is still waiting for its incomplete result.
                    scheduler.runTaskAsynchronously(plugin,()->{
                        try { result.complete(Scheduler.awaitUpdate(retry)); }
                        catch (Throwable problem) { result.completeExceptionally(problem); }
                    });
                    scheduler.runTaskAsynchronously(plugin,()->spare.complete(pool.getCorePoolSize()==base+1 &&
                            pool.getMaximumPoolSize()==base+1 && !retry.isDone()));
                    scheduler.heartbeat();
                    h.require(spare.get(5,TimeUnit.SECONDS) && !result.isDone(),
                            "the next wait can still start exactly one spare");
                    retry.complete("current");
                    h.require("current".equals(result.get(5,TimeUnit.SECONDS)) && !upstream.isDone() &&
                            pool.getCorePoolSize()==base && pool.getMaximumPoolSize()==base,
                            "the next successful wait restores capacity and leaves the first request alone");
                    release.countDown();
                    for (var blocker:blockers) h.require(blocker.get(5,TimeUnit.SECONDS),"blocker timed out");
                } finally {
                    pool.setThreadFactory(factory);
                    attempt.countDown();
                    release.countDown();
                    upstream.complete("cleanup");
                    retry.complete("cleanup");
                }
            }
        }
        System.out.println("QUIET_RESERVE update failures restored");
    }

    private static void quietWorkerContext(BridgeTest h,org.bukkit.plugin.Plugin plugin) throws Exception {
        var field=Scheduler.class.getDeclaredField("workers");
        field.setAccessible(true);
        var children=new AtomicInteger();
        var inherited=new AtomicInteger();
        // Give each entry point the first launch on a fresh pool. A single worker makes
        // the following executor barrier wait for the scheduler's own completion cleanup.
        for (boolean paper:new boolean[]{false,true}) try (var scheduler=new Scheduler()) {
            scheduler.enable(plugin);
            var workers=(ScheduledThreadPoolExecutor)field.get(scheduler);
            workers.setCorePoolSize(1);
            var marker=new InheritableThreadLocal<Object>() {
                @Override protected Object childValue(Object parent) {
                    children.incrementAndGet();
                    scheduler.handoffsIdle(); // Reenter the submitting scheduler from thread construction.
                    return parent;
                }
            };
            var calls=new AtomicInteger();
            Runnable body=()->{
                if (marker.get()!=null) inherited.incrementAndGet();
                if (!h.primary() && scheduler.inAsyncTask()) calls.incrementAndGet();
            };
            ScheduledTask handle=null;
            marker.set(new Object());
            try {
                if (paper) handle=scheduler.async.runNow(plugin,t->body.run());
                else { scheduler.runTaskAsynchronously(plugin,body);scheduler.heartbeat(); }
            } finally { marker.remove(); }
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.require(calls.get()==1 && (!paper || handle.getExecutionState()==ScheduledTask.ExecutionState.FINISHED)
                    && scheduler.handoffsIdle() && scheduler.getPendingTasks().isEmpty()
                    && scheduler.getActiveWorkers().isEmpty() && workers.getQueue().isEmpty(),
                    "worker did not finish exactly once or retained work, paper="+paper);
        }
        h.require(children.get()==0 && inherited.get()==0,
                "plugin worker inherited submitting context: childValue="+children.get()+" visible="+inherited.get());
        System.out.println("QUIET_RESERVE worker context isolated");
    }

    private static void lateNotice(BridgeTest h,org.bukkit.plugin.Plugin plugin) throws Exception {
        for (boolean restart:new boolean[]{false,true}) try (var scheduler=new Scheduler();var other=new Scheduler()) {
            scheduler.enable(plugin);
            var received=new CompletableFuture<Void>();
            var task=CmiAccess.publish(scheduler,plugin,()->received.complete(null),received);
            h.require(task!=null && !received.isDone(),"active return must wait for the owner");
            scheduler.heartbeat();
            h.require(received.isDone() && !received.isCancelled(),"active return was discarded");

            var entered=new CountDownLatch(1);
            var release=new CountDownLatch(1);
            var denied=new CompletableFuture<Boolean>();
            var unrelated=new CompletableFuture<Void>();
            scheduler.runTaskAsynchronously(plugin,()->{
                try {
                    if (scheduler.retiredReturn(plugin)) throw new AssertionError("active worker marked stale");
                    entered.countDown();
                    if (!release.await(5,TimeUnit.SECONDS)) throw new AssertionError("disable timed out");
                    boolean stale=scheduler.retiredReturn(plugin) && !other.retiredReturn(plugin);
                    try {
                        CmiAccess.publish(scheduler,plugin,()->unrelated.complete(null),unrelated);
                        denied.complete(false);
                    } catch (IllegalPluginAccessException expected) { denied.complete(stale); }
                } catch (Throwable failure) { denied.completeExceptionally(failure); }
            });
            scheduler.heartbeat();
            try {
                h.require(entered.await(5,TimeUnit.SECONDS),"query did not start");
                scheduler.disable(plugin);
                if (restart) scheduler.enable(plugin);
            } finally { release.countDown(); }
            h.require(denied.get(5,TimeUnit.SECONDS),"unverified callback must still throw after disable");
            scheduler.heartbeat();
            h.require(!unrelated.isDone() && !scheduler.retiredReturn(plugin),"foreign notification affected");
        }
    }

    private static void failedSubmission(BridgeTest host,org.bukkit.plugin.Plugin plugin) throws Exception {
        try (var scheduler=new Scheduler()) {
            scheduler.enable(plugin);
            var field=Scheduler.class.getDeclaredField("workers");
            field.setAccessible(true);
            var workers=(ScheduledThreadPoolExecutor)field.get(scheduler);
            var factory=workers.getThreadFactory();
            var marker=new InternalError("synthetic worker start failure");
            var runs=new AtomicInteger();
            workers.setThreadFactory(r->{ throw marker; });
            try { scheduler.async.runNow(plugin,t->runs.incrementAndGet());throw new AssertionError("ignored Paper failure"); }
            catch (InternalError thrown) { host.require(thrown==marker,"changed Paper worker start failure"); }
            try {
                scheduler.async.runDelayed(plugin,t->runs.incrementAndGet(),1,TimeUnit.DAYS);
                throw new AssertionError("ignored delayed Paper failure");
            } catch (InternalError thrown) { host.require(thrown==marker,"changed delayed Paper failure"); }
            try {
                scheduler.async.runAtFixedRate(plugin,t->runs.incrementAndGet(),1,1,TimeUnit.DAYS);
                throw new AssertionError("ignored Paper timer failure");
            } catch (InternalError thrown) { host.require(thrown==marker,"changed Paper timer failure"); }
            var task=scheduler.runTaskTimerAsynchronously(plugin,runs::incrementAndGet,1,1);
            var next=scheduler.callSyncMethod(plugin,host::primary);
            try { scheduler.heartbeat(); throw new AssertionError("ignored failed submission"); }
            catch (InternalError thrown) { host.require(thrown==marker,"changed worker start failure"); }
            finally { workers.setThreadFactory(factory); }
            host.require(task.isCancelled() && !scheduler.isQueued(task.getTaskId()) && !next.isDone(),
                    "failed async submission left a live job");
            host.require(workers.getQueue().isEmpty(),"rejected tasks retained in the worker queue");
            // Restart the worker and prove the failed submissions cannot replay.
            workers.setCorePoolSize(1);
            workers.submit(()->{}).get(3,TimeUnit.SECONDS);
            host.require(workers.getQueue().isEmpty(),"failed submission retained executor work");
            scheduler.heartbeat();
            host.require(next.isDone() && next.get(1,TimeUnit.SECONDS) && runs.get()==0 &&
                    scheduler.getPendingTasks().isEmpty(),"replayed rejected task or lost heartbeat suffix");
        }
    }
    private static void failedHeartbeat(BridgeTest h,org.bukkit.plugin.Plugin plugin,boolean restart) throws Exception {
        try (var scheduler=new Scheduler()) {
            scheduler.enable(plugin);
            var marker=new InternalError("synthetic heartbeat failure");
            var events=new ArrayList<String>();
            var cancelled=new AtomicReference<BukkitTask>();
            scheduler.runTask(plugin,()->events.add("before"));
            var bad=scheduler.runTask(plugin,()->{
                events.add("throw");
                cancelled.get().cancel();
                if (restart) {
                    scheduler.disable(plugin);
                    scheduler.enable(plugin);
                }
                throw marker;
            });
            cancelled.set(scheduler.runTask(plugin,()->events.add("cancelled")));
            var survivor=scheduler.runTask(plugin,()->events.add("once"));
            var paper=scheduler.global.run(plugin,t->events.add("global"));
            var future=scheduler.callSyncMethod(plugin,h::primary);
            try { scheduler.heartbeat();throw new AssertionError("swallowed heartbeat failure"); }
            catch (InternalError actual) { h.require(actual==marker,"heartbeat changed the fatal error"); }
            h.require(events.equals(List.of("before","throw")) && !scheduler.isQueued(bad.getTaskId())
                    && cancelled.get().isCancelled(),"failed heartbeat ran past the failing task "+events);
            h.require(scheduler.isQueued(survivor.getTaskId())==!restart && paper.isCancelled()==restart
                    && future.isCancelled()==restart && future.isDone()==restart,"wrong detached task state");
            scheduler.runTask(plugin,()->events.add("fresh"));
            scheduler.heartbeat();
            var expected=restart ? List.of("before","throw","fresh") : List.of("before","throw","once","global","fresh");
            h.require(events.equals(expected),"heartbeat suffix after fatal callback restart="+restart+" "+events);
            h.require((restart ? future.isCancelled() : future.isDone() && future.get(1,TimeUnit.SECONDS))
                    && scheduler.getPendingTasks().isEmpty(),"stranded synchronous handoff");
            scheduler.heartbeat();
            h.require(events.equals(expected) && scheduler.getPendingTasks().isEmpty(),"heartbeat replayed work "+events);
        }
    }
    private static void quietHandoff(BridgeTest h,PluginRuntime b,org.bukkit.plugin.Plugin plugin) throws Exception {
        var scheduler=Bukkit.getScheduler();
        var field=Scheduler.class.getDeclaredField("workers");
        field.setAccessible(true);
        var workers=(ScheduledThreadPoolExecutor)field.get(b.scheduler);
        int original=workers.getCorePoolSize();
        var unblockPool=new CountDownLatch(1);
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var posted=new CompletableFuture<BukkitTask>();
        var calls=new AtomicInteger();
        var callbackThread=new AtomicReference<Thread>();
        var repeats=new AtomicInteger();
        var delayed=new AtomicInteger();
        var stop=new QuietShutdown();
        // Before the first heartbeat, one worker gives the empty submit below FIFO
        // ordering after Job.run's finally, including removal from the scheduler.
        h.require(workers.getPoolSize()==0,"use a fresh runtime before its first heartbeat");
        workers.setCorePoolSize(1);
        var repeat=scheduler.runTaskTimerAsynchronously(plugin,repeats::incrementAndGet,1,200);
        var later=scheduler.runTaskLaterAsynchronously(plugin,delayed::incrementAndGet,200);
        try {
            h.cycle(b);
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.cycle(b); // Drain Welcome.onEnable's own async-to-owner handoff.
            String initial=b.shutdownBlocker();
            h.require(initial.equals("none"),"idle scheduler snapshot was "+initial);
            h.require(repeats.get()==1 && delayed.get()==0 && scheduler.isQueued(repeat.getTaskId()) &&
                    scheduler.isQueued(later.getTaskId()) && b.tryQuiesce(),
                    "future repeat and delayed work do not block a quiet stop");
            b.resumeChannels();

            int start=h.age;
            long tickNanos=TimeUnit.MILLISECONDS.toNanos(50);
            h.require(stop.begin(start,0,7),"arm the explicit stop");
            for (int i=1;i<58;i++) h.cycle(b);
            var rounds=new AtomicInteger();
            var parent=scheduler.runTaskTimerAsynchronously(plugin,()->{
                if (rounds.incrementAndGet()==1) return;
                entered.countDown();
                try {
                    if (h.primary() || !release.await(5,TimeUnit.SECONDS))
                        throw new AssertionError("worker was inline or not released");
                    posted.complete(scheduler.runTask(plugin,()->{
                        callbackThread.set(Thread.currentThread());
                        calls.incrementAndGet();
                    }));
                } catch (Throwable failure) { posted.completeExceptionally(failure); }
            },1,2);
            h.cycle(b);
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.cycle(b);
            h.require(rounds.get()==1 && !scheduler.isCurrentlyRunning(parent.getTaskId())
                    && b.scheduler.handoffsIdle(),"two-tick repeat did not go idle between runs");
            var blocker=workers.submit(()->{ return unblockPool.await(5,TimeUnit.SECONDS); });
            h.cycle(b);
            h.require(h.age-start==60 && b.channelsIdle() && entered.getCount()==1
                    && scheduler.isQueued(parent.getTaskId()) && !scheduler.isCurrentlyRunning(parent.getTaskId())
                    && b.shutdownBlocker().equals("bukkit_dispatched taskId="+parent.getTaskId()+" kind=BUKKIT")
                    && stop.step(h.age,60*tickNanos,7,true,b::tryQuiesce)==State.WAITING,
                    "a dispatched worker must not disappear between the tick queue and the pool");
            unblockPool.countDown();
            h.require(blocker.get(5,TimeUnit.SECONDS) && entered.await(5,TimeUnit.SECONDS) && scheduler.isCurrentlyRunning(parent.getTaskId()) &&
                    !posted.isDone() && b.channelsIdle() &&
                    b.shutdownBlocker().equals("running taskId="+parent.getTaskId()+" kind=BUKKIT"),
                    "the worker is running with idle channels");
            h.require(stop.step(h.age,60*tickNanos,7,true,b::tryQuiesce)==State.WAITING && stop.waiting(),
                    "an active worker must delay the final shutdown decision");
            parent.cancel();
            h.require(parent.isCancelled() && scheduler.isCurrentlyRunning(parent.getTaskId()) &&
                    b.shutdownBlocker().equals("running taskId="+parent.getTaskId()+" kind=BUKKIT") && !b.tryQuiesce(),
                    "cancelling future rounds cannot retire the running worker");

            h.cycle(b); // Submit the callback after this tick's owner batch has closed.
            release.countDown();
            var reply=posted.get(5,TimeUnit.SECONDS);
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.require(!scheduler.isCurrentlyRunning(parent.getTaskId()) && !scheduler.isQueued(parent.getTaskId()) &&
                    scheduler.isQueued(reply.getTaskId()) && calls.get()==0 && b.channelsIdle() &&
                    b.shutdownBlocker().equals("owner_return taskId="+reply.getTaskId()+" kind=BUKKIT"),
                    "only the direct return to the owner remains outstanding");
            h.require(stop.step(h.age,61*tickNanos,7,true,b::tryQuiesce)==State.WAITING && stop.waiting(),
                    "a queued owner callback must outlive its worker for shutdown accounting");

            h.cycle(b);
            h.require(callbackThread.get()==h.owner && calls.get()==1 && !scheduler.isQueued(reply.getTaskId()) &&
                    b.shutdownBlocker().equals("none"),
                    "the return runs once on the next owner heartbeat");
            h.require(stop.step(h.age,62*tickNanos,7,true,b::tryQuiesce)==State.READY && !stop.waiting(),
                    "the completed handoff permits shutdown");
            b.resumeChannels(); // Simulate a cancelled final halt, without closing the fixture.
            h.cycle(b);
            h.require(stop.step(h.age,63*tickNanos,7,true,b::tryQuiesce)==State.IDLE && calls.get()==1 &&
                    rounds.get()==2 && repeats.get()==1 && delayed.get()==0 && !repeat.isCancelled() && !later.isCancelled() &&
                    b.tryQuiesce(),"no second delivery, no cancelled future work, and quiescence can be retried");
            b.resumeChannels();
            quietPaperQueue(h,b,plugin,workers);
            quietPaperTimer(h,b,plugin,workers);
            quietNewWork(h,b,plugin,workers,true);
            quietNewWork(h,b,plugin,workers,false);
            quietTimerRollback(h,b,plugin,workers);
            quietBusyRollback(h,b,plugin);
            quietResumeFailure(h,b,plugin,workers,new RejectedExecutionException("first relaunch"),new InternalError("second relaunch"));
            quietResumeFailure(h,b,plugin,workers,new java.io.IOException("checked relaunch"),new IllegalStateException("second relaunch"));
        } finally {
            unblockPool.countDown();
            release.countDown();
            stop.cancel();
            b.resumeChannels();
            repeat.cancel();
            later.cancel();
            workers.setCorePoolSize(original);
        }
    }

    private static void quietPaperQueue(BridgeTest h,PluginRuntime b,org.bukkit.plugin.Plugin plugin,
                                        ScheduledThreadPoolExecutor workers) throws Exception {
        var async=Bukkit.getAsyncScheduler();
        var occupied=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var calls=new AtomicInteger();
        var unexpected=new AtomicInteger();
        var callbackThread=new AtomicReference<Thread>();
        var tasks=new ArrayList<ScheduledTask>();
        // The blocker is deliberately outside Scheduler.jobs. It occupies the only
        // worker without making any plugin job active or the channel queue busy.
        var blocker=workers.submit(()->{
            occupied.countDown();
            return release.await(5,TimeUnit.SECONDS);
        });
        try {
            h.require(occupied.await(5,TimeUnit.SECONDS) && !blocker.isDone() && workers.getQueue().isEmpty(),
                    "the single worker must be occupied before queuing Paper work");
            var later=async.runDelayed(plugin,t->unexpected.incrementAndGet(),1,TimeUnit.DAYS);
            tasks.add(later);
            var timer=async.runAtFixedRate(plugin,t->unexpected.incrementAndGet(),1,1,TimeUnit.DAYS);
            tasks.add(timer);
            h.require(workers.getQueue().size()==2 && !blocker.isDone() && unexpected.get()==0 &&
                    later.getExecutionState()==ScheduledTask.ExecutionState.IDLE &&
                    timer.getExecutionState()==ScheduledTask.ExecutionState.IDLE && b.channelsIdle() &&
                    b.shutdownBlocker().equals("none") && b.tryQuiesce(),
                    "future Paper timers must not block a quiet stop");
            b.resumeChannels();

            var cancelled=async.runNow(plugin,t->unexpected.incrementAndGet());
            tasks.add(cancelled);
            h.require(workers.getQueue().size()==3 && !blocker.isDone() && unexpected.get()==0 &&
                    cancelled.getExecutionState()==ScheduledTask.ExecutionState.IDLE && b.channelsIdle() &&
                    b.shutdownBlocker().matches("paper_due taskId=[1-9][0-9]* kind=ASYNC") && !b.tryQuiesce(),
                    "a due Paper runNow must block shutdown while queued behind the worker");
            h.require(cancelled.cancel()==ScheduledTask.CancelledState.CANCELLED_BY_CALLER &&
                    cancelled.isCancelled() && workers.getQueue().size()==2 &&
                    b.shutdownBlocker().equals("none") && b.tryQuiesce(),
                    "cancelling a queued Paper job removes its reservation immediately");
            b.resumeChannels();

            var now=async.runNow(plugin,t->{
                callbackThread.set(Thread.currentThread());
                calls.incrementAndGet();
            });
            tasks.add(now);
            h.require(workers.getQueue().size()==3 && !blocker.isDone() && calls.get()==0 &&
                    now.getExecutionState()==ScheduledTask.ExecutionState.IDLE && b.channelsIdle() && !b.tryQuiesce(),
                    "a second due Paper job must independently prevent shutdown");
            release.countDown();
            h.require(blocker.get(5,TimeUnit.SECONDS),"the test released the worker before its timeout");
            workers.submit(()->{}).get(5,TimeUnit.SECONDS); // FIFO fence after Job.run's cleanup.
            h.require(now.getExecutionState()==ScheduledTask.ExecutionState.FINISHED &&
                    callbackThread.get()!=null && callbackThread.get()!=h.owner && calls.get()==1 &&
                    unexpected.get()==0 && workers.getQueue().size()==2 && b.tryQuiesce(),
                    "only the live Paper job runs once, then shutdown is permitted");
            b.resumeChannels();
            later.cancel();
            timer.cancel();
            h.require(later.isCancelled() && timer.isCancelled() && workers.getQueue().isEmpty() &&
                    unexpected.get()==0 && calls.get()==1 && b.tryQuiesce(),
                    "cancelling both future Paper tasks leaves no queued work or shutdown reservation");
        } finally {
            release.countDown();
            b.resumeChannels();
            for (var task:tasks) task.cancel();
        }
    }

    private static void quietPaperTimer(BridgeTest h,PluginRuntime b,org.bukkit.plugin.Plugin plugin,
                                        ScheduledThreadPoolExecutor workers) throws Exception {
        var occupied=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var runs=new AtomicInteger();
        var blocker=workers.submit(()->{
            occupied.countDown();
            return release.await(5,TimeUnit.SECONDS);
        });
        ScheduledTask timer=null;
        try {
            h.require(occupied.await(5,TimeUnit.SECONDS) && workers.getQueue().isEmpty() && b.tryQuiesce(),
                    "the unrelated blocker alone does not prevent a quiet stop");
            b.resumeChannels();
            timer=Bukkit.getAsyncScheduler().runAtFixedRate(plugin,t->runs.incrementAndGet(),
                    1,TimeUnit.DAYS.toNanos(1),TimeUnit.NANOSECONDS);
            h.require(workers.getQueue().size()==1 && workers.getQueue().peek() instanceof Delayed due &&
                    due.getDelay(TimeUnit.NANOSECONDS)<=0 && !blocker.isDone() && runs.get()==0 &&
                    timer.getExecutionState()==ScheduledTask.ExecutionState.IDLE,
                    "the first Paper timer invocation is due and still queued");
            h.require(b.channelsIdle() && b.shutdownBlocker().matches("paper_due taskId=[1-9][0-9]* kind=ASYNC") &&
                    !b.tryQuiesce(),
                    "a due periodic invocation must block shutdown before its worker starts");
            release.countDown();
            h.require(blocker.get(5,TimeUnit.SECONDS),"the timer blocker was released before its timeout");
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.require(runs.get()==1 && timer.getExecutionState()==ScheduledTask.ExecutionState.IDLE &&
                    workers.getQueue().size()==1 && workers.getQueue().peek() instanceof Delayed future &&
                    future.getDelay(TimeUnit.NANOSECONDS)>0 && b.shutdownBlocker().equals("none") && b.tryQuiesce(),
                    "only the first invocation ran and its next deadline is still in the future");
            b.resumeChannels();
            timer.cancel();
            h.require(timer.isCancelled() && runs.get()==1 && workers.getQueue().isEmpty() && b.tryQuiesce(),
                    "the remaining Paper timer can be revoked without leaving a shutdown reservation");
        } finally {
            release.countDown();
            b.resumeChannels();
            if (timer!=null) timer.cancel();
        }
    }

    private static void quietNewWork(BridgeTest h,PluginRuntime b,org.bukkit.plugin.Plugin plugin,
                                     ScheduledThreadPoolExecutor workers,boolean paper) throws Exception {
        String phase=paper ? "paper-runNow" : "bukkit-async";
        System.out.println("QUIET_RESERVE "+phase+" begin");
        var bukkit=Bukkit.getScheduler();
        var async=Bukkit.getAsyncScheduler();
        var paperHandle=new AtomicReference<ScheduledTask>();
        var bukkitHandle=new AtomicReference<BukkitTask>();
        var callback=new AtomicReference<Thread>();
        var calls=new AtomicInteger();
        Runnable body=()->{ callback.set(Thread.currentThread()); calls.incrementAndGet(); };
        var occupied=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var blocker=workers.submit(()->{
            occupied.countDown();
            return release.await(10,TimeUnit.SECONDS);
        });
        var submitter=Executors.newSingleThreadExecutor(r->{
            var t=new Thread(r,"quiet-reservation-submitter");
            t.setDaemon(true);
            return t;
        });
        try {
            h.require(occupied.await(5,TimeUnit.SECONDS) && workers.getQueue().isEmpty() && b.tryQuiesce(),
                    phase+" cannot reserve with the unrelated worker occupied");
            // A submitter must get an answer without waiting for owner progress or resume.
            boolean accepted=submitter.submit(()->{
                try {
                    if (paper) paperHandle.set(Objects.requireNonNull(async.runNow(plugin,t->body.run())));
                    else bukkitHandle.set(Objects.requireNonNull(bukkit.runTaskAsynchronously(plugin,body)));
                    return true;
                } catch (RejectedExecutionException reserved) { return false; }
            }).get(3,TimeUnit.SECONDS);
            // Bukkit async normally dispatches from the next heartbeat. Paper runNow
            // goes directly to the pool. Keep the final stop reservation throughout.
            if (!paper) h.cycle(b);
            release.countDown();
            h.require(blocker.get(5,TimeUnit.SECONDS),phase+" worker blocker timed out");
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.require(calls.get()==0 && callback.get()==null && (!accepted ||
                    !(paper ? paperHandle.get().isCancelled() : bukkitHandle.get().isCancelled())),
                    phase+" ran or discarded accepted work while shutdown was reserved");
            System.out.println("QUIET_RESERVE "+phase+(accepted ? " deferred" : " rejected"));
            b.resumeChannels();
            h.cycle(b);
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.cycle(b);
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.require(calls.get()==(accepted ? 1 : 0) && (!accepted || callback.get()!=null && callback.get()!=h.owner)
                    && workers.getQueue().isEmpty() && b.tryQuiesce(),
                    phase+" must deliver only accepted work exactly once after rollback");
            System.out.println("QUIET_RESERVE "+phase+" restored");
        } finally {
            release.countDown();
            b.resumeChannels();
            submitter.shutdownNow();
            h.require(submitter.awaitTermination(5,TimeUnit.SECONDS),phase+" submitter did not exit");
            if (paperHandle.get()!=null) paperHandle.get().cancel();
            if (bukkitHandle.get()!=null) bukkitHandle.get().cancel();
        }
    }

    private static void quietTimerRollback(BridgeTest h,PluginRuntime b,org.bukkit.plugin.Plugin plugin,
                                           ScheduledThreadPoolExecutor workers) throws Exception {
        System.out.println("QUIET_RESERVE timers begin");
        var async=Bukkit.getAsyncScheduler();
        var once=new AtomicInteger();
        var periodic=new AtomicInteger();
        var withdrawn=new AtomicInteger();
        var onOwner=new AtomicBoolean();
        var tasks=new ArrayList<ScheduledTask>();
        try {
            var single=async.runDelayed(plugin,t->{
                if (h.primary()) onOwner.set(true);
                once.incrementAndGet();
            },1,TimeUnit.SECONDS);
            tasks.add(single);
            var timer=async.runAtFixedRate(plugin,t->{
                if (h.primary()) onOwner.set(true);
                periodic.incrementAndGet();
            },1,TimeUnit.DAYS.toSeconds(1),TimeUnit.SECONDS);
            tasks.add(timer);
            var cancel=async.runDelayed(plugin,t->withdrawn.incrementAndGet(),1,TimeUnit.SECONDS);
            tasks.add(cancel);
            h.require(workers.getQueue().size()==3 && workers.getQueue().peek() instanceof Delayed first &&
                    first.getDelay(TimeUnit.NANOSECONDS)>0 && b.tryQuiesce(),
                    "reserve before the first registered Paper timer is due");
            // All three deadlines precede this independent probe. On a single worker
            // the probe also proves a reserved launch did not park the shared pool.
            workers.schedule(()->{},1,TimeUnit.SECONDS).get(5,TimeUnit.SECONDS);
            h.require(once.get()==0 && periodic.get()==0 && withdrawn.get()==0 &&
                    !single.isCancelled() && !timer.isCancelled() && !cancel.isCancelled() &&
                    !b.shutdownBlocker().startsWith("paper_due"),
                    "a registered Paper timer ran or was discarded while shutdown was reserved");
            h.require(cancel.cancel()==ScheduledTask.CancelledState.CANCELLED_BY_CALLER && cancel.isCancelled(),
                    "a held one-shot must remain cancellable before rollback");
            System.out.println("QUIET_RESERVE timers held-and-cancelled");
            b.resumeChannels();
            h.cycle(b);
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.require(once.get()==1 && periodic.get()==1 && withdrawn.get()==0 && !onOwner.get() &&
                    single.getExecutionState()==ScheduledTask.ExecutionState.FINISHED &&
                    timer.getExecutionState()==ScheduledTask.ExecutionState.IDLE && b.tryQuiesce(),
                    "rollback must deliver each held invocation once and skip the withdrawn job");
            b.resumeChannels();
            h.cycle(b);
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.require(once.get()==1 && periodic.get()==1 && withdrawn.get()==0 && !onOwner.get() &&
                    workers.getQueue().size()==1 && workers.getQueue().peek() instanceof Delayed future &&
                    future.getDelay(TimeUnit.NANOSECONDS)>0,
                    "a second reserve and rollback must not replay already delivered timers");
            timer.cancel();
            h.require(timer.isCancelled() && workers.getQueue().isEmpty() && b.tryQuiesce(),
                    "the remaining future timer can be cancelled without a leaked reservation");
            System.out.println("QUIET_RESERVE timers restored");
        } finally {
            b.resumeChannels();
            for (var task:tasks) task.cancel();
        }
    }

    private static void quietBusyRollback(BridgeTest h,PluginRuntime b,org.bukkit.plugin.Plugin plugin) throws Exception {
        var endpoint=Soil.plugin(plugin);
        var expected=endpoint.hasPermission(h.user,"soil.welcome");
        var pending=endpoint.hasPermissionAsync(h.user,"soil.welcome");
        h.require(!pending.isDone() && !b.channelsIdle() && b.scheduler.handoffsIdle() &&
                b.shutdownBlocker().equals("channels") && !b.tryQuiesce(),
                "a busy channel must roll back the scheduler reservation");
        var afterBusy=b.scheduler.callSyncMethod(plugin,h::primary);
        h.cycle(b);
        h.require(afterBusy.get(1,TimeUnit.SECONDS) && pending.get(1,TimeUnit.SECONDS)==expected && b.channelsIdle(),
                "failed reservation stranded a handoff or the accepted permission lookup");

        var calls=new AtomicInteger();
        var queued=b.scheduler.callSyncMethod(plugin,calls::incrementAndGet);
        try {
            h.require(b.tryQuiesce() && !b.tryQuiesce(),"a duplicate reservation must fail");
            var refused=endpoint.hasPermissionAsync(h.user,"soil.welcome");
            h.cycle(b);
            h.require(!queued.isDone() && calls.get()==0 && refused.isCompletedExceptionally() &&
                    refused.handle((v,t)->t instanceof IllegalStateException).join() && b.channelsIdle(),
                    "a duplicate attempt reopened the scheduler or the channel");
        } finally { b.resumeChannels(); }
        b.resumeChannels();
        var fresh=b.scheduler.callSyncMethod(plugin,calls::incrementAndGet);
        var lookup=endpoint.hasPermissionAsync(h.user,"soil.welcome");
        h.cycle(b);
        h.cycle(b);
        h.require(queued.get(1,TimeUnit.SECONDS)==1 && fresh.get(1,TimeUnit.SECONDS)==2 && calls.get()==2 &&
                lookup.get(1,TimeUnit.SECONDS)==expected && b.channelsIdle() && b.scheduler.handoffsIdle(),
                "rollback must deliver saved and fresh work once in owner order");
        System.out.println("QUIET_RESERVE busy and duplicate restored");
    }

    private static void holdTimers(BridgeTest h,PluginRuntime b,ScheduledThreadPoolExecutor workers) throws Exception {
        h.require(workers.getQueue().size()==2 && b.tryQuiesce(),"reserve before both delayed launches");
        // Advance the executor's two queued launches on its real worker, without racing a deadline.
        // Their plugin callbacks must stay dormant until the reservation is released.
        for (int i=0;i<2;i++) {
            var launch=workers.getQueue().peek();
            h.require(launch instanceof RunnableScheduledFuture<?> && workers.remove(launch),"missing Paper launch");
            workers.submit(launch).get(5,TimeUnit.SECONDS);
        }
        h.require(workers.getQueue().isEmpty() && workers.getPoolSize()==1 && workers.getCorePoolSize()==1,
                "rollback fault injection needs a single worker and an empty queue");
    }

    private static void quietResumeFailure(BridgeTest h,PluginRuntime b,org.bukkit.plugin.Plugin plugin,
                                           ScheduledThreadPoolExecutor workers,Throwable firstFailure,Throwable lastFailure) throws Exception {
        var calls=new AtomicInteger();
        var async=Bukkit.getAsyncScheduler();
        var first=async.runDelayed(plugin,t->calls.incrementAndGet(),1,TimeUnit.DAYS);
        var second=async.runDelayed(plugin,t->calls.incrementAndGet(),1,TimeUnit.DAYS);
        var starts=new AtomicInteger();
        var factory=workers.getThreadFactory();
        Throwable failure=null;
        try {
            holdTimers(h,b,workers);
            h.require(calls.get()==0 && !first.isCancelled() && !second.isCancelled(),"held timers were lost");
            // With one existing worker and an empty queue, increasing the core size starts no
            // thread until schedule() enqueues each relaunch and attempts to expand the pool.
            workers.setCorePoolSize(2);
            workers.setThreadFactory(r->failStart(starts.incrementAndGet()==1 ? firstFailure : lastFailure));
            try { b.resumeChannels(); }
            catch (Throwable thrown) { failure=thrown; }
            finally { workers.setThreadFactory(factory);workers.setCorePoolSize(1); }
            h.require(starts.get()==2 && first.isCancelled() && second.isCancelled() && calls.get()==0,
                    "a failed restart must cancel its handle and still attempt the remaining timer");
            var query=Soil.plugin(plugin).hasPermissionAsync(h.user,"soil.welcome");
            var sync=b.scheduler.callSyncMethod(plugin,h::primary);
            var fresh=async.runNow(plugin,t->calls.incrementAndGet());
            workers.submit(()->{}).get(5,TimeUnit.SECONDS);
            h.cycle(b);
            h.require(sync.get(1,TimeUnit.SECONDS) && query.isDone() && !query.isCompletedExceptionally() &&
                    fresh.getExecutionState()==ScheduledTask.ExecutionState.FINISHED && calls.get()==1 &&
                    workers.getQueue().isEmpty() && b.tryQuiesce(),"relaunch failures left the runtime reserved");
            if (lastFailure instanceof Error) {
                h.require(failure==lastFailure && Arrays.equals(lastFailure.getSuppressed(),new Throwable[]{firstFailure}),
                        "a fatal relaunch failure must retain the earlier rejection as suppressed");
                System.out.println("QUIET_RESERVE relaunch failures restored");
            } else {
                h.require(failure instanceof CompletionException && failure.getCause()==firstFailure
                        && Arrays.equals(firstFailure.getSuppressed(),new Throwable[]{lastFailure}),
                        "a checked launch failure must retain later failures");
                System.out.println("QUIET_RESERVE checked relaunch failures restored");
            }
        } finally {
            workers.setThreadFactory(factory);
            workers.setCorePoolSize(1);
            first.cancel();
            second.cancel();
            b.resumeChannels();
        }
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
        var h=new BridgeTest(root) {
            Abilities flight=new Abilities(false,false,0.2F,0.1F);
            int nativeReads;
            @Override public Abilities abilities(UUID id) {
                if (!primary() || !user.equals(id)) throw new AssertionError("flight owner");
                nativeReads++;
                if (flight==null) throw new IllegalStateException("native flight state unavailable");
                return flight;
            }
            @Override public EntityInfo vehicle(UUID id) {
                if (!primary() || !user.equals(id)) throw new AssertionError("vehicle owner");
                nativeReads++;
                return new EntityInfo(new UUID(0,42),"minecraft:boat",42,user(id).position(),null,0,0,0);
            }
        };
        quietShutdown(h);
        var b=new PluginRuntime();
        var release=new CountDownLatch(1);
        var lateRelease=new CountDownLatch(1);
        try {
            b.start(h);
            var plugin=b.getPlugin("SoilWelcome");
            var scheduler=Bukkit.getScheduler();
            var loaded=scheduler.getMainThreadExecutor(plugin);
            h.require(rejected(()->loaded.execute(()->{})),"a loaded plugin cannot run work until enabled");
            b.ready();
            quietHandoff(h,b,plugin);
            checkUpdateReject(h,plugin);
            lateNotice(h,plugin);
            quietWorkerContext(h,plugin);
            failedSubmission(h,plugin);
            failedHeartbeat(h,plugin,true);
            failedHeartbeat(h,plugin,false);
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
                        rejected(b::shutdownBlocker) && rejected(()->world.getBlockAt(1,2,3)));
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
            var saved=new ArrayList<Boolean>();
            var quit=new Listener(){};
            b.registerEvent(PlayerQuitEvent.class,quit,EventPriority.HIGH,(l,event)->{
                var leaving=((PlayerQuitEvent)event).getPlayer();
                h.flight=new Abilities(true,true,0.2F,0.1F);
                scheduler.runTask(plugin,()->{
                    int before=h.nativeReads;
                    saved.add(leaving.isFlying());
                    saved.add(leaving.getAllowFlight() && h.nativeReads==before);
                });
                scheduler.runTask(plugin,()->{
                    int before=h.nativeReads;
                    saved.add(leaving.getVehicle()==null && h.nativeReads==before);
                });
            },plugin);
            try { b.quit(h.user); }
            finally { HandlerList.unregisterAll(quit); }
            h.require(retired.get()==1 && old.isCancelled() && !first.isOnline(),"logout retires only live jobs");
            h.require(!entity.execute(plugin,()->{},null,1) && entity.run(plugin,t->{},null)==null,"closed player scheduler");
            h.flight=new Abilities(false,false,0.2F,0.1F);
            var next=Bukkit.getPlayer(h.user);
            h.require(first!=next && next.isOnline(),"new login, different session");
            h.require(!next.isFlying() && !next.getAllowFlight() && next.getVehicle()!=null,"new login uses live state");
            next.getScheduler().execute(plugin,()->order.add("new"),null,1);
            h.cycle(b);h.cycle(b);h.cycle(b);
            h.require(order.size()==6 && order.get(5).equals("new") && retired.get()==1,"no stale work after reconnect");
            h.require(saved.equals(List.of(true,true,true)),"both delayed quit callbacks see only the old flight and no vehicle");
            // A heartbeat can refresh the current login's flight snapshot independently of the retired callbacks.
            int reads=h.nativeReads;
            h.require(rejected(()->first.setFlying(false)) && rejected(()->first.setAllowFlight(false)) &&
                    rejected(first::getFlySpeed) && rejected(first::isInsideVehicle),"quit state does not reopen other player operations");
            h.require(CompletableFuture.supplyAsync(()->rejected(first::isFlying) && rejected(first::getAllowFlight) &&
                    rejected(first::getVehicle)).get(3,TimeUnit.SECONDS),"quit reads still require the owner");
            h.require(h.nativeReads==reads,"retired player never queries the replacement login");

            // An in-flight query can return after disable but before the next enable.
            var lateEntered=new CountDownLatch(1);
            var denied=new CompletableFuture<Boolean>();
            var late=scheduler.runTaskAsynchronously(plugin,()->{
                lateEntered.countDown();
                try {
                    if (!lateRelease.await(5,TimeUnit.SECONDS)) throw new AssertionError("disable timed out");
                    scheduler.runTask(plugin,()->order.add("late"));
                    denied.complete(false);
                } catch (IllegalPluginAccessException expected) { denied.complete(true); }
                catch (Throwable failure) { denied.completeExceptionally(failure); }
            });
            h.cycle(b);
            h.require(lateEntered.await(5,TimeUnit.SECONDS),"worker started before disable");
            var syncResult=scheduler.callSyncMethod(plugin,h::primary);
            var oldExecutor=scheduler.getMainThreadExecutor(plugin);
            h.require(submitted.get(1,TimeUnit.SECONDS),"a pre-enable executor works after the first enable");
            var longJob=Bukkit.getAsyncScheduler().runDelayed(plugin,t->order.add("late"),1,TimeUnit.DAYS);
            var later=global.run(plugin,t->order.add("late"));
            h.require(!(later instanceof Runnable),"scheduled handles cannot invoke owner callbacks");
            var query=endpoint.hasPermissionAsync(h.user,"soil.welcome");
            b.disablePlugin(plugin);
            h.require(!plugin.isEnabled() && scheduler.isCurrentlyRunning(late.getTaskId()) &&
                    b.shutdownBlocker().equals("running taskId="+late.getTaskId()+" kind=BUKKIT"),
                    "disable revokes submissions while the worker returns");
            lateRelease.countDown();
            h.require(denied.get(5,TimeUnit.SECONDS),"a disabled worker cannot enqueue an owner callback");
            // The callback signals before Job.run's finally removes the running worker.
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while (scheduler.isCurrentlyRunning(late.getTaskId()) && System.nanoTime()-until<0) Thread.sleep(1);
            h.require(!scheduler.isCurrentlyRunning(late.getTaskId()) && scheduler.getPendingTasks().isEmpty() &&
                    b.shutdownBlocker().equals("none"),"worker left a stale job after disable");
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
            h.flight=null;
            b.quit(h.user);
            h.require(!next.isOnline() && rejected(next::isFlying) && rejected(next::getAllowFlight) && next.getVehicle()==null,
                    "a missing flight snapshot cannot block retirement or fabricate flight values");
            var candidate=Bukkit.getPlayer(h.user);
            var callbacks=new ArrayList<String>();
            var restarted=new ArrayList<String>();
            var hook=plugin.getClass().getField("enableHook");
            var enabledTask=new AtomicReference<BukkitTask>();
            var delayed=new AtomicReference<ScheduledTask>();
            var enabledFuture=new AtomicReference<Future<Boolean>>();
            var blockedHandles=new AtomicInteger();
            var executorEvents=new ArrayList<String>();
            var escaped=new AtomicReference<Executor>();
            hook.set(plugin,(Runnable)()->{
                enabledTask.set(scheduler.runTask(plugin,()->restarted.add("enabled")));
                global.run(plugin,t->restarted.add("global"));
                enabledFuture.set(scheduler.callSyncMethod(plugin,h::primary));
                scheduler.getMainThreadExecutor(plugin).execute(()->executorEvents.add(h.primary() ? "enabled" : "off thread"));
                delayed.set(Bukkit.getAsyncScheduler().runDelayed(plugin,t->restarted.add("late"),1,TimeUnit.DAYS));
            });
            Runnable cancelFromOld=()->{
                scheduler.cancelTask(enabledTask.get().getTaskId());
                scheduler.cancelTasks(plugin);
                global.cancelTasks(plugin);
                Bukkit.getAsyncScheduler().cancelTasks(plugin);
                if (rejected(enabledTask.get()::cancel)) blockedHandles.incrementAndGet();
                if (rejected(delayed.get()::cancel)) blockedHandles.incrementAndGet();
                if (!enabledFuture.get().cancel(true)) blockedHandles.incrementAndGet();
            };
            var ending=candidate.getScheduler();
            ending.run(plugin,t->callbacks.add("unexpected"),()->{
                b.disablePlugin(plugin);
                b.enablePlugin(plugin);
                callbacks.add("restart");
                cancelFromOld.run();
                if (rejected(()->scheduler.runTask(plugin,()->restarted.add("retired")))) restarted.add("retirement rejected");
            });
            ending.run(plugin,t->callbacks.add("unexpected"),()->callbacks.add("stale"));
            b.api.retire(h.user);
            h.require(rejected(candidate::isFlying) && rejected(candidate::getAllowFlight) && rejected(candidate::getVehicle),
                    "retirement without a quit event has no final player state");
            h.require(callbacks.equals(List.of("restart")) && Soil.plugin(plugin)!=again,
                    "a restart in the first retirement callback revokes the remaining old callbacks");
            Bukkit.getPlayer(h.user).getScheduler().run(plugin,t->callbacks.add("unexpected"),()->callbacks.add("fresh"));
            b.api.retire(h.user);
            h.require(callbacks.equals(List.of("restart","fresh")),"new retirement callbacks survive the restart");
            var firstDelay=delayed.get();
            var firstFuture=enabledFuture.get();
            h.cycle(b);
            scheduler.runTask(plugin,()->{
                b.disablePlugin(plugin);
                b.enablePlugin(plugin);
                cancelFromOld.run();
                if (rejected(()->global.run(plugin,t->restarted.add("old")))) restarted.add("sync rejected");
                if (rejected(()->escaped.set(scheduler.getMainThreadExecutor(plugin)))) executorEvents.add("rejected");
            });
            h.cycle(b);
            if (escaped.get()!=null) CompletableFuture.runAsync(()->escaped.get().execute(()->executorEvents.add("escaped")))
                    .get(3,TimeUnit.SECONDS);
            h.cycle(b);
            hook.set(plugin,null);
            h.require(executorEvents.equals(List.of("enabled","rejected","enabled")),"cross-cycle main thread executors "+executorEvents);
            h.require(blockedHandles.get()==6 && firstFuture.get(1,TimeUnit.SECONDS)
                    && enabledFuture.get().get(1,TimeUnit.SECONDS),"cross-cycle handle protection "+blockedHandles);
            h.require(restarted.equals(List.of("retirement rejected","enabled","global","sync rejected","enabled","global"))
                    && firstDelay.isCancelled() && !delayed.get().isCancelled(),
                    "cross-cycle scheduling or cancellation "+restarted+" delayedCancelled="+delayed.get().isCancelled());
            Bukkit.getAsyncScheduler().cancelTasks(plugin);
            h.require(delayed.get().isCancelled(),"current cycle can still cancel its own async tasks");
        } finally {
            lateRelease.countDown();
            release.countDown();
            b.close();
        }
        h.require(!Soil.available(),"API detached");
        System.out.println("PASS "+h.checks+" scheduling, session and cancellation checks");
    }
}

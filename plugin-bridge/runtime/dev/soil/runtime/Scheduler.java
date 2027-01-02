package dev.soil.runtime;

import io.papermc.paper.threadedregions.scheduler.*;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.*;
import org.bukkit.World;
import org.bukkit.plugin.*;
import org.bukkit.scheduler.*;

/**
 * Bukkit delays are server ticks. Paper async delays use real time.
 * A due batch is detached before callbacks run. No plugin code executes under the queue monitor.
 * Synchronous tasks always run on Forge's authoritative server thread, including region and
 * entity callbacks. Soil workers never receive these plugin callbacks.
 */
final class Scheduler implements BukkitScheduler, AutoCloseable {
    private enum Kind { BUKKIT, GLOBAL, REGION, ENTITY, ASYNC }
    private static final int MAX_TASKS=16_384;
    private static final ThreadLocal<Job> CURRENT_JOB=new ThreadLocal<>();
    private final Object lock=new Object();
    private final Map<Integer,Job> jobs=new LinkedHashMap<>();
    private final PriorityQueue<Job> queue=new PriorityQueue<>(Comparator
        .comparingLong((Job j)->j.due).thenComparingInt(j->j.id));
    // A plugin object can be enabled again while callbacks from its prior cycle unwind.
    private final Map<Plugin,Object> accepting=new IdentityHashMap<>();
    private final Map<Plugin,Executor> mainExecutors=new IdentityHashMap<>();
    private final ScheduledThreadPoolExecutor workers;
    private final int parallelism=Math.min(4,Math.max(2,Runtime.getRuntime().availableProcessors()/4));
    private int updateWaits;
    private volatile boolean closed;
    private boolean quiescing;
    private final ArrayDeque<Job> held=new ArrayDeque<>();
    private int nextId;
    private long tick;
    Scheduler() {
        AtomicInteger ids=new AtomicInteger();
        workers=new ScheduledThreadPoolExecutor(parallelism,r->{
            // A shared worker must not inherit a plugin callback or its thread-local state.
            Thread t=new Thread(null,r,"Soil-Plugin-Async-"+ids.incrementAndGet(),0L,false);
            t.setDaemon(true);
            t.setContextClassLoader(Scheduler.class.getClassLoader());
            return t;
        }) {
            @Override protected <V> RunnableScheduledFuture<V> decorateTask(Runnable r,RunnableScheduledFuture<V> task) {
                // A thread factory can fail after enqueue. Capture even a delayed timer before that point.
                if (r instanceof Launch launch) launch.job().submitted=task;
                return task;
            }
        };
        workers.setMaximumPoolSize(parallelism);
        workers.setRemoveOnCancelPolicy(true);
        workers.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        workers.setKeepAliveTime(30,TimeUnit.SECONDS);
        workers.allowCoreThreadTimeOut(true);
    }
    private void restoreWorkerLimit() {
        workers.setCorePoolSize(parallelism);
        workers.setMaximumPoolSize(parallelism);
    }
    boolean inAsyncTask() {
        var job=CURRENT_JOB.get();
        return job!=null && !job.sync && !closed && job.runningOn(this);
    }
    // The pinned EssentialsX checker waits on a second job in the same pool.
    // Cover the waiting worker once per scheduler, never once per request.
    static Object awaitUpdate(CompletableFuture<?> result) throws InterruptedException,ExecutionException {
        var job=CURRENT_JOB.get();
        if (job==null || job.sync || result.isDone() || job.plugin.getClass().getClassLoader()!=Thread.currentThread().getContextClassLoader())
            return result.get();
        return job.waitForUpdate(result);
    }
    private record Worker(int id,Plugin plugin,Thread thread) implements BukkitWorker {
        public int getTaskId() { return id; }
        public Plugin getOwner() { return plugin; }
        public Thread getThread() { return thread; }
    }
    private record Launch(Job job) implements Runnable {
        public void run() { job.run(); }
    }
    private final class Job implements ScheduledTask {
        final int id;
        final Plugin plugin;
        final Object cycle;
        final Kind kind;
        final boolean sync;
        final long period;
        final Consumer<Job> action;
        final EntityTasks scope;
        final Runnable retired;
        final FutureTask<?> result;
        final BukkitTask view=new BukkitTask() {
            public int getTaskId() { return id; }
            public Plugin getOwner() { return plugin; }
            public boolean isSync() { return sync; }
            public boolean isCancelled() { return Job.this.isCancelled(); }
            public void cancel() { Job.this.cancel(); }
        };
        long due;
        Thread thread;
        RunnableScheduledFuture<?> submitted;
        boolean ownerReturn;
        private CompletableFuture<?> update;
        private volatile boolean disabled;
        volatile ExecutionState state=ExecutionState.IDLE;
        Job(int id,Plugin plugin,Kind kind,boolean sync,long period,Consumer<Job> action,
                EntityTasks scope,Runnable retired,FutureTask<?> result) {
            this.id=id;
            this.plugin=plugin;
            cycle=accepting.get(plugin);
            this.kind=kind;
            this.sync=sync;
            this.period=period;
            this.action=action;
            this.scope=scope;
            this.retired=retired;
            this.result=result;
        }
        private boolean runningOn(Scheduler scheduler) {
            return Scheduler.this==scheduler && !disabled && state==ExecutionState.RUNNING;
        }
        public Plugin getOwningPlugin() { return plugin; }
        public boolean isRepeatingTask() { return period>0; }
        private Object waitForUpdate(CompletableFuture<?> result) throws InterruptedException,ExecutionException {
            // Only this private wait is cancelled on disable. The upstream
            // result and other jobs running on the same pool are untouched.
            var local=result.copy();
            synchronized(lock) {
                if (closed || disabled) throw new InterruptedException("Plugin stopped");
                if (updateWaits==0) {
                    workers.setMaximumPoolSize(parallelism+1);
                    try { workers.setCorePoolSize(parallelism+1); }
                    catch (Throwable failure) {
                        // The executor raises its core limit before asking the factory for a spare.
                        restoreWorkerLimit();
                        throw failure;
                    }
                }
                updateWaits++;
                update=local;
            }
            try { return local.get(); }
            catch (CancellationException stopped) { throw new InterruptedException("Plugin stopped"); }
            finally {
                synchronized(lock) {
                    update=null;
                    if (--updateWaits==0) restoreWorkerLimit();
                }
            }
        }
        public ExecutionState getExecutionState() { return state; }
        public CancelledState cancel() {
            synchronized(lock) {
                if (accepting.get(plugin)==cycle && staleCaller(plugin,cycle))
                    throw new IllegalPluginAccessException("Task belongs to a new plugin cycle");
                return cancelInternal();
            }
        }
        private CancelledState cancelInternal() {
            synchronized(lock) {
                switch(state) {
                    case CANCELLED: return CancelledState.CANCELLED_ALREADY;
                    case CANCELLED_RUNNING: return CancelledState.NEXT_RUNS_CANCELLED_ALREADY;
                    case FINISHED: return CancelledState.ALREADY_EXECUTED;
                    case RUNNING:
                        if (period==0) return CancelledState.RUNNING;
                        state=ExecutionState.CANCELLED_RUNNING;
                        if (submitted!=null) submitted.cancel(false);
                        return CancelledState.NEXT_RUNS_CANCELLED;
                    default:
                        state=ExecutionState.CANCELLED;
                        jobs.remove(id);
                        queue.remove(this);
                        if (submitted!=null) submitted.cancel(false);
                        if (result!=null) result.cancel(false);
                        return CancelledState.CANCELLED_BY_CALLER;
                }
            }
        }
        private void invoke(boolean retirement) throws Exception {
            var previous=CURRENT_JOB.get();
            CURRENT_JOB.set(this);
            try {
                PluginAccess.call(plugin,()->{
                    if (retirement) retired.run(); else action.accept(this);
                    return null;
                });
            } finally {
                if (previous==null) CURRENT_JOB.remove(); else CURRENT_JOB.set(previous);
            }
        }
        private void submit(long delayNanos) {
            try {
                var launch=new Launch(this);
                if (kind==Kind.BUKKIT || period==0) workers.schedule(launch,delayNanos,TimeUnit.NANOSECONDS);
                else workers.scheduleAtFixedRate(launch,delayNanos,period,TimeUnit.NANOSECONDS);
            } catch (Throwable failure) {
                // The executor may have queued a copy before its worker failed to start.
                cancelInternal();
                throw failure;
            }
        }
        private void run() {
            synchronized(lock) {
                if (state!=ExecutionState.IDLE) return;
                if (closed || accepting.get(plugin)!=cycle) { cancelInternal(); return; }
                if (quiescing && kind==Kind.ASYNC) {
                    // Suspend the executor timer, keeping the plugin handle cancellable until rollback.
                    submitted.cancel(false);
                    held.addLast(this);
                    return;
                }
                state=ExecutionState.RUNNING;
                thread=Thread.currentThread();
            }
            boolean error=false;
            try {
                invoke(false);
            } catch (Throwable t) {
                if (!sync && (closed || disabled) && t instanceof InterruptedException) {
                    if (closed) Thread.currentThread().interrupt();
                } else {
                    error=true;
                    PluginAccess.error(plugin.getName()+" task "+id,t);
                }
            } finally {
                synchronized(lock) {
                    thread=null;
                    if (period==0 || closed || accepting.get(plugin)!=cycle || state==ExecutionState.CANCELLED_RUNNING ||
                            (error && kind!=Kind.BUKKIT)) {
                        state=period==0 ? ExecutionState.FINISHED : ExecutionState.CANCELLED;
                        jobs.remove(id);
                        if (period>0 && submitted!=null) submitted.cancel(false);
                    } else {
                        state=ExecutionState.IDLE;
                        if (kind!=Kind.ASYNC) enqueue(this,period);
                    }
                }
            }
        }
    }
    // Count dispatched work until its return to the owner. A future Paper timer can stay idle.
    private Job firstHandoff() {
        for (var j:jobs.values()) {
            if (j.ownerReturn || j.thread!=null) return j;
            if (j.sync) continue;
            var task=j.submitted;
            if (task!=null && !task.isDone() &&
                    (j.kind==Kind.BUKKIT || task.getDelay(TimeUnit.NANOSECONDS)<=0)) return j;
        }
        return null;
    }
    boolean handoffsIdle() {
        synchronized(lock) { return firstHandoff()==null; }
    }
    String shutdownBlocker() {
        synchronized(lock) {
            var j=firstHandoff();
            if (j==null) return "none";
            String reason=j.thread!=null ? "running" : j.ownerReturn ? "owner_return" :
                    j.kind==Kind.BUKKIT ? "bukkit_dispatched" : "paper_due";
            return reason+" taskId="+j.id+" kind="+j.kind;
        }
    }
    boolean tryQuiesce() {
        synchronized(lock) {
            if (closed || quiescing || firstHandoff()!=null) return false;
            quiescing=true;
            return true;
        }
    }
    void resume() {
        synchronized(lock) {
            if (closed || !quiescing) return;
            quiescing=false;
            Throwable failure=null;
            while (!held.isEmpty()) {
                var job=held.removeFirst();
                if (job.state!=ExecutionState.IDLE || accepting.get(job.plugin)!=job.cycle) continue;
                try { job.submit(0); }
                catch (Throwable e) {
                    // A failed launch cancels only this job. Release the remaining timers as well.
                    var root=PluginAccess.root(e);
                    Throwable next=root instanceof VirtualMachineError || root instanceof ThreadDeath ? root : e;
                    if (failure==null) failure=next;
                    else if (severity(next)>severity(failure)) {
                        next.addSuppressed(failure);
                        failure=next;
                    } else if (failure!=next) failure.addSuppressed(next);
                }
            }
            if (failure instanceof Error e) throw e;
            if (failure instanceof RuntimeException e) throw e;
            if (failure!=null) throw new CompletionException(failure);
        }
    }
    private static int severity(Throwable failure) {
        if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) return 2;
        return failure instanceof Error ? 1 : 0;
    }
    private void enqueue(Job j,long delay) {
        j.due=tick+Math.min(Long.MAX_VALUE-tick,Math.max(1,delay));
        queue.add(j);
    }
    private static boolean staleCaller(Plugin plugin,Object cycle) {
        var caller=CURRENT_JOB.get();
        return caller!=null && caller.plugin==plugin && caller.cycle!=cycle;
    }
    boolean retiredReturn(Plugin plugin) {
        var parent=CURRENT_JOB.get();
        if (parent==null || parent.plugin!=plugin || parent.sync || parent.kind!=Kind.BUKKIT || parent.period!=0)
            return false;
        synchronized(lock) {
            return jobs.get(parent.id)==parent && accepting.get(plugin)!=parent.cycle;
        }
    }
    private Job schedule(Plugin p,Kind kind,boolean sync,Consumer<Job> action,long delay,long period,
                         TimeUnit unit,EntityTasks scope,Runnable retired,FutureTask<?> result) {
        Objects.requireNonNull(p,"plugin");
        Objects.requireNonNull(action,"task");
        if (kind!=Kind.BUKKIT && (delay<0 || period<0)) throw new IllegalArgumentException("Invalid schedule");
        synchronized(lock) {
            var cycle=accepting.get(p);
            if (closed || cycle==null || staleCaller(p,cycle))
                throw new IllegalPluginAccessException("Plugin is disabled");
            if (scope!=null && !scope.active) return null;
            if (quiescing) throw new RejectedExecutionException("Plugin scheduler is stopping");
            if (jobs.size()>=MAX_TASKS) throw new RejectedExecutionException("Plugin scheduler queue is full");
            do { nextId=nextId==Integer.MAX_VALUE ? 1 : nextId+1; } while(jobs.containsKey(nextId));
            // Bukkit periods are ticks. Paper async periods stay in nanoseconds across a cancelled halt.
            if (kind==Kind.ASYNC) period=unit.toNanos(period);
            var job=new Job(nextId,p,kind,sync,Math.max(0,period),action,scope,retired,result);
            if (sync && delay<=1 && job.period==0) {
                var parent=CURRENT_JOB.get();
                job.ownerReturn=parent!=null && !parent.sync && jobs.get(parent.id)==parent;
            }
            jobs.put(job.id,job);
            if (kind==Kind.ASYNC) job.submit(unit.toNanos(delay));
            else enqueue(job,delay);
            return job;
        }
    }
    // A plugin can cache an executor during construction or onLoad. Scheduling
    // remains closed until enable, and disable removes the entire registration.
    void loading(Plugin p) { synchronized(lock) { mainExecutors.put(p,null); } }
    // An old callback can restart its own plugin. The nested onEnable and
    // enable event belong to the new cycle, the returning caller still doesn't.
    AutoCloseable enteringEnable(Plugin p) {
        var previous=CURRENT_JOB.get();
        if (previous==null || previous.plugin!=p) return ()->{};
        CURRENT_JOB.remove();
        return ()->CURRENT_JOB.set(previous);
    }
    void enable(Plugin p) { synchronized(lock) { accepting.computeIfAbsent(p,key->new Object()); } }
    void disable(Plugin p) {
        synchronized(lock) {
            accepting.remove(p);
            mainExecutors.remove(p);
            for (var job:jobs.values()) if (job.plugin==p && !job.sync) {
                job.disabled=true;
                if (job.update!=null) job.update.cancel(false);
            }
            cancelAll(p,null);
        }
    }
    void heartbeat() {
        List<Job> batch=null;
        synchronized(lock) {
            if (quiescing) return;
            ++tick;
            while (!queue.isEmpty() && queue.peek().due<=tick) {
                if (batch==null) batch=new ArrayList<>();
                batch.add(queue.remove());
            }
        }
        if (batch==null) return;
        int next=0;
        try {
            while (next<batch.size()) {
                Job j=batch.get(next++);
                if (j.sync) j.run();
                else synchronized(lock) {
                    if (closed || j.state!=ExecutionState.IDLE) continue;
                    j.submit(0);
                }
            }
        } finally {
            // A fatal callback leaves the untouched suffix detached. Preserve its original due times.
            if (next<batch.size()) synchronized(lock) {
                for (;next<batch.size();next++) {
                    Job j=batch.get(next);
                    if (!closed && j.state==ExecutionState.IDLE && accepting.get(j.plugin)==j.cycle) queue.add(j);
                }
            }
        }
    }
    private void cancelAll(Plugin p,Kind filter) {
        synchronized(lock) {
            // Lifecycle cleanup has no filter and must always retire every job.
            if (filter!=null && staleCaller(p,accepting.get(p))) return;
            for (var j:new ArrayList<>(jobs.values()))
                if ((p==null || j.plugin==p) && (filter==null || j.kind==filter)) j.cancelInternal();
        }
    }
    public void close() {
        synchronized(lock) {
            closed=true;
            held.clear();
            accepting.clear();
            mainExecutors.clear();
            cancelAll(null,null);
        }
        workers.shutdownNow();
        try {
            if (!workers.awaitTermination(3,TimeUnit.SECONDS))
                PluginAccess.LOG.warning("Plugin async tasks still running after shutdown timeout");
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    public void cancelTask(int id) {
        synchronized(lock) {
            var j=jobs.get(id);
            if (j!=null && !staleCaller(j.plugin,j.cycle)) j.cancelInternal();
        }
    }
    public void cancelTasks(Plugin p) { cancelAll(Objects.requireNonNull(p),Kind.BUKKIT); }
    public boolean isCurrentlyRunning(int id) { synchronized(lock) { var j=jobs.get(id);return j!=null && j.thread!=null; } }
    public boolean isQueued(int id) {
        synchronized(lock) {
            var j=jobs.get(id);
            return j!=null && (j.state==ExecutionState.IDLE || (j.state==ExecutionState.RUNNING && j.period>0));
        }
    }
    public List<BukkitWorker> getActiveWorkers() {
        synchronized(lock) {
            List<BukkitWorker> result=new ArrayList<>();
            for(var j:jobs.values()) if (!j.sync && j.thread!=null) result.add(new Worker(j.id,j.plugin,j.thread));
            return result;
        }
    }
    public List<BukkitTask> getPendingTasks() {
        synchronized(lock) {
            var result=new ArrayList<BukkitTask>();
            for(var j:jobs.values()) if (j.kind==Kind.BUKKIT && isQueued(j.id)) result.add(j.view);
            return result;
        }
    }
    public <T> Future<T> callSyncMethod(Plugin p,Callable<T> callable) {
        var future=new FutureTask<T>(callable);
        var job=schedule(p,Kind.BUKKIT,true,j->future.run(),1,0,null,null,null,future);
        // Only the heartbeat may run the callable. Job.cancel atomically removes queued
        // work and refuses cancellation once the Forge owner has started executing it.
        return new Future<>() {
            public boolean cancel(boolean mayInterruptIfRunning) {
                return !staleCaller(p,job.cycle) && job.cancelInternal()==CancelledState.CANCELLED_BY_CALLER;
            }
            public boolean isCancelled() { return future.isCancelled(); }
            public boolean isDone() { return future.isDone(); }
            public T get() throws InterruptedException,ExecutionException { return future.get(); }
            public T get(long timeout,TimeUnit unit) throws InterruptedException,ExecutionException,TimeoutException {
                return future.get(timeout,unit);
            }
        };
    }
    public Executor getMainThreadExecutor(Plugin p) {
        Objects.requireNonNull(p);
        synchronized(lock) {
            if (closed || staleCaller(p,accepting.get(p)) || (!accepting.containsKey(p) && !mainExecutors.containsKey(p)))
                throw new IllegalPluginAccessException("Plugin is disabled");
            return mainExecutors.computeIfAbsent(p,owner->new Executor() {
                public void execute(Runnable command) {
                    synchronized(lock) {
                        if (mainExecutors.get(owner)!=this) throw new IllegalPluginAccessException("Plugin executor expired");
                        runTask(owner,command);
                    }
                }
            });
        }
    }
    private static long positive(long n) {
        if (n<1) throw new IllegalArgumentException("Delay and period must be positive");
        return n;
    }
    private static Consumer<Job> runnable(Runnable r) { Objects.requireNonNull(r);return j->r.run(); }
    private static Consumer<Job> paper(Consumer<ScheduledTask> c) { Objects.requireNonNull(c);return j->c.accept(j); }
    private BukkitTask bukkit(Plugin p,boolean sync,Consumer<BukkitTask> c,long delay,long period) {
        Objects.requireNonNull(c);
        return schedule(p,Kind.BUKKIT,sync,j->c.accept(j.view),delay,period,null,null,null,null).view;
    }
    private BukkitTask bukkit(Plugin p,boolean sync,Runnable r,long delay,long period) {
        return schedule(p,Kind.BUKKIT,sync,runnable(r),delay,period,null,null,null,null).view;
    }
    public int scheduleSyncDelayedTask(Plugin p,Runnable r,long delay) { return runTaskLater(p,r,delay).getTaskId(); }
    public int scheduleSyncDelayedTask(Plugin p,BukkitRunnable r,long delay) { return scheduleSyncDelayedTask(p,(Runnable)r,delay); }
    public int scheduleSyncDelayedTask(Plugin p,Runnable r) { return scheduleSyncDelayedTask(p,r,1); }
    public int scheduleSyncDelayedTask(Plugin p,BukkitRunnable r) { return scheduleSyncDelayedTask(p,(Runnable)r,1); }
    public int scheduleSyncRepeatingTask(Plugin p,Runnable r,long d,long n) { return runTaskTimer(p,r,d,n).getTaskId(); }
    public int scheduleSyncRepeatingTask(Plugin p,BukkitRunnable r,long d,long n) { return scheduleSyncRepeatingTask(p,(Runnable)r,d,n); }
    public int scheduleAsyncDelayedTask(Plugin p,Runnable r,long d) { return runTaskLaterAsynchronously(p,r,d).getTaskId(); }
    public int scheduleAsyncDelayedTask(Plugin p,Runnable r) { return scheduleAsyncDelayedTask(p,r,1); }
    public int scheduleAsyncRepeatingTask(Plugin p,Runnable r,long d,long n) { return runTaskTimerAsynchronously(p,r,d,n).getTaskId(); }
    public BukkitTask runTask(Plugin p,Runnable r) { return bukkit(p,true,r,1,0); }
    public BukkitTask runTask(Plugin p,BukkitRunnable r) { return runTask(p,(Runnable)r); }
    public void runTask(Plugin p,Consumer<BukkitTask> r) { bukkit(p,true,r,1,0); }
    public BukkitTask runTaskAsynchronously(Plugin p,Runnable r) { return bukkit(p,false,r,1,0); }
    public BukkitTask runTaskAsynchronously(Plugin p,BukkitRunnable r) { return runTaskAsynchronously(p,(Runnable)r); }
    public void runTaskAsynchronously(Plugin p,Consumer<BukkitTask> r) { bukkit(p,false,r,1,0); }
    public BukkitTask runTaskLater(Plugin p,Runnable r,long d) { return bukkit(p,true,r,d,0); }
    public BukkitTask runTaskLater(Plugin p,BukkitRunnable r,long d) { return runTaskLater(p,(Runnable)r,d); }
    public void runTaskLater(Plugin p,Consumer<BukkitTask> r,long d) { bukkit(p,true,r,d,0); }
    public BukkitTask runTaskLaterAsynchronously(Plugin p,Runnable r,long d) { return bukkit(p,false,r,d,0); }
    public BukkitTask runTaskLaterAsynchronously(Plugin p,BukkitRunnable r,long d) { return runTaskLaterAsynchronously(p,(Runnable)r,d); }
    public void runTaskLaterAsynchronously(Plugin p,Consumer<BukkitTask> r,long d) { bukkit(p,false,r,d,0); }
    public BukkitTask runTaskTimer(Plugin p,Runnable r,long d,long n) { return bukkit(p,true,r,d,n==0 ? 1 : n); }
    public BukkitTask runTaskTimer(Plugin p,BukkitRunnable r,long d,long n) { return runTaskTimer(p,(Runnable)r,d,n); }
    public void runTaskTimer(Plugin p,Consumer<BukkitTask> r,long d,long n) { bukkit(p,true,r,d,n==0 ? 1 : n); }
    public BukkitTask runTaskTimerAsynchronously(Plugin p,Runnable r,long d,long n) { return bukkit(p,false,r,d,n==0 ? 1 : n); }
    public BukkitTask runTaskTimerAsynchronously(Plugin p,BukkitRunnable r,long d,long n) { return runTaskTimerAsynchronously(p,(Runnable)r,d,n); }
    public void runTaskTimerAsynchronously(Plugin p,Consumer<BukkitTask> r,long d,long n) { bukkit(p,false,r,d,n==0 ? 1 : n); }
    final GlobalRegionScheduler global=new GlobalRegionScheduler() {
        public void execute(Plugin p,Runnable r) { schedule(p,Kind.GLOBAL,true,runnable(r),1,0,null,null,null,null); }
        public ScheduledTask run(Plugin p,Consumer<ScheduledTask> c) { return runDelayed(p,c,1); }
        public ScheduledTask runDelayed(Plugin p,Consumer<ScheduledTask> c,long d) {
            return schedule(p,Kind.GLOBAL,true,paper(c),positive(d),0,null,null,null,null);
        }
        public ScheduledTask runAtFixedRate(Plugin p,Consumer<ScheduledTask> c,long d,long n) {
            return schedule(p,Kind.GLOBAL,true,paper(c),positive(d),positive(n),null,null,null,null);
        }
        public void cancelTasks(Plugin p) { cancelAll(Objects.requireNonNull(p),Kind.GLOBAL); }
    };
    final RegionScheduler regions=new RegionScheduler() {
        public void execute(Plugin p,World w,int x,int z,Runnable r) {
            Objects.requireNonNull(w);
            schedule(p,Kind.REGION,true,runnable(r),1,0,null,null,null,null);
        }
        public ScheduledTask run(Plugin p,World w,int x,int z,Consumer<ScheduledTask> c) { return runDelayed(p,w,x,z,c,1); }
        public ScheduledTask runDelayed(Plugin p,World w,int x,int z,Consumer<ScheduledTask> c,long d) {
            Objects.requireNonNull(w);
            return schedule(p,Kind.REGION,true,paper(c),positive(d),0,null,null,null,null);
        }
        public ScheduledTask runAtFixedRate(Plugin p,World w,int x,int z,Consumer<ScheduledTask> c,long d,long n) {
            Objects.requireNonNull(w);
            return schedule(p,Kind.REGION,true,paper(c),positive(d),positive(n),null,null,null,null);
        }
    };
    final AsyncScheduler async=new AsyncScheduler() {
        public ScheduledTask runNow(Plugin p,Consumer<ScheduledTask> c) {
            return schedule(p,Kind.ASYNC,false,paper(c),0,0,TimeUnit.MILLISECONDS,null,null,null);
        }
        public ScheduledTask runDelayed(Plugin p,Consumer<ScheduledTask> c,long d,TimeUnit unit) {
            return schedule(p,Kind.ASYNC,false,paper(c),positive(d),0,Objects.requireNonNull(unit),null,null,null);
        }
        public ScheduledTask runAtFixedRate(Plugin p,Consumer<ScheduledTask> c,long d,long n,TimeUnit unit) {
            return schedule(p,Kind.ASYNC,false,paper(c),positive(d),positive(n),Objects.requireNonNull(unit),null,null,null);
        }
        public void cancelTasks(Plugin p) { cancelAll(Objects.requireNonNull(p),Kind.ASYNC); }
    };
    final class EntityTasks implements EntityScheduler {
        private boolean active=true;
        public boolean execute(Plugin p,Runnable r,Runnable retired,long d) {
            return schedule(p,Kind.ENTITY,true,runnable(r),Math.max(1,d),0,null,this,retired,null)!=null;
        }
        public ScheduledTask run(Plugin p,Consumer<ScheduledTask> c,Runnable retired) {
            return runDelayed(p,c,retired,1);
        }
        public ScheduledTask runDelayed(Plugin p,Consumer<ScheduledTask> c,Runnable retired,long d) {
            return schedule(p,Kind.ENTITY,true,paper(c),positive(d),0,null,this,retired,null);
        }
        public ScheduledTask runAtFixedRate(Plugin p,Consumer<ScheduledTask> c,Runnable retired,long d,long n) {
            return schedule(p,Kind.ENTITY,true,paper(c),positive(d),positive(n),null,this,retired,null);
        }
        void retire() {
            List<Job> abandoned=new ArrayList<>();
            synchronized(lock) {
                active=false;
                for (var j:new ArrayList<>(jobs.values())) {
                    if (j.scope!=this) continue;
                    var state=j.cancelInternal();
                    if (j.retired!=null && (state==CancelledState.CANCELLED_BY_CALLER ||
                            state==CancelledState.NEXT_RUNS_CANCELLED)) abandoned.add(j);
                }
            }
            for (var j:abandoned) {
                synchronized(lock) { if (accepting.get(j.plugin)!=j.cycle) continue; }
                if (!j.plugin.isEnabled()) continue;
                try { j.invoke(true); }
                catch(Throwable t) { PluginAccess.error(j.plugin.getName()+" retired task",t); }
            }
        }
    }
}

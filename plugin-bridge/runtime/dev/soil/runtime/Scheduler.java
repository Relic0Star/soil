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
    private static final ThreadLocal<Job> ASYNC_JOB=new ThreadLocal<>();
    private final Object lock=new Object();
    private final Map<Integer,Job> jobs=new LinkedHashMap<>();
    private final PriorityQueue<Job> queue=new PriorityQueue<>(Comparator
        .comparingLong((Job j)->j.due).thenComparingInt(j->j.id));
    private final Set<Plugin> accepting=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Plugin,Executor> mainExecutors=new IdentityHashMap<>();
    private final ScheduledThreadPoolExecutor workers;
    private final int parallelism=Math.min(4,Math.max(2,Runtime.getRuntime().availableProcessors()/4));
    private int updateWaits;
    private volatile boolean closed;
    private int nextId;
    private long tick;
    Scheduler() {
        AtomicInteger ids=new AtomicInteger();
        workers=new ScheduledThreadPoolExecutor(parallelism,r->{
            Thread t=new Thread(r,"Soil-Plugin-Async-"+ids.incrementAndGet());
            t.setDaemon(true);
            t.setContextClassLoader(Scheduler.class.getClassLoader());
            return t;
        });
        workers.setMaximumPoolSize(parallelism);
        workers.setRemoveOnCancelPolicy(true);
        workers.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        workers.setKeepAliveTime(30,TimeUnit.SECONDS);
        workers.allowCoreThreadTimeOut(true);
    }
    // The pinned EssentialsX checker waits on a second job in the same pool.
    // Cover the waiting worker once per scheduler, never once per request.
    static Object awaitUpdate(CompletableFuture<?> result) throws InterruptedException,ExecutionException {
        var job=ASYNC_JOB.get();
        if (job==null || result.isDone() || job.plugin.getClass().getClassLoader()!=Thread.currentThread().getContextClassLoader())
            return result.get();
        return job.waitForUpdate(result);
    }
    private record Worker(int id,Plugin plugin,Thread thread) implements BukkitWorker {
        public int getTaskId() { return id; }
        public Plugin getOwner() { return plugin; }
        public Thread getThread() { return thread; }
    }
    private final class Job implements ScheduledTask {
        final int id;
        final Plugin plugin;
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
        Future<?> submitted;
        private CompletableFuture<?> update;
        private volatile boolean disabled;
        volatile ExecutionState state=ExecutionState.IDLE;
        Job(int id,Plugin plugin,Kind kind,boolean sync,long period,Consumer<Job> action,
                EntityTasks scope,Runnable retired,FutureTask<?> result) {
            this.id=id;
            this.plugin=plugin;
            this.kind=kind;
            this.sync=sync;
            this.period=period;
            this.action=action;
            this.scope=scope;
            this.retired=retired;
            this.result=result;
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
                    workers.setCorePoolSize(parallelism+1);
                }
                updateWaits++;
                update=local;
            }
            try { return local.get(); }
            catch (CancellationException stopped) { throw new InterruptedException("Plugin stopped"); }
            finally {
                synchronized(lock) {
                    update=null;
                    if (--updateWaits==0) {
                        workers.setCorePoolSize(parallelism);
                        workers.setMaximumPoolSize(parallelism);
                    }
                }
            }
        }
        public ExecutionState getExecutionState() { return state; }
        public CancelledState cancel() {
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
        private void run() {
            synchronized(lock) {
                if (state!=ExecutionState.IDLE) return;
                if (closed || !accepting.contains(plugin)) { cancel(); return; }
                state=ExecutionState.RUNNING;
                thread=Thread.currentThread();
            }
            boolean error=false;
            try {
                if (!sync) ASYNC_JOB.set(this);
                PluginAccess.call(plugin,()->{ action.accept(this); return null; });
            } catch (Throwable t) {
                if (!sync && (closed || disabled) && t instanceof InterruptedException) {
                    if (closed) Thread.currentThread().interrupt();
                } else {
                    error=true;
                    PluginAccess.error(plugin.getName()+" task "+id,t);
                }
            } finally {
                if (!sync) ASYNC_JOB.remove();
                synchronized(lock) {
                    thread=null;
                    if (period==0 || closed || !accepting.contains(plugin) || state==ExecutionState.CANCELLED_RUNNING ||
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
    private void enqueue(Job j,long delay) {
        j.due=tick+Math.min(Long.MAX_VALUE-tick,Math.max(1,delay));
        queue.add(j);
    }
    private Job schedule(Plugin p,Kind kind,boolean sync,Consumer<Job> action,long delay,long period,
                         TimeUnit unit,EntityTasks scope,Runnable retired,FutureTask<?> result) {
        Objects.requireNonNull(p,"plugin");
        Objects.requireNonNull(action,"task");
        if (kind!=Kind.BUKKIT && (delay<0 || period<0)) throw new IllegalArgumentException("Invalid schedule");
        synchronized(lock) {
            if (closed || !accepting.contains(p)) throw new IllegalPluginAccessException("Plugin is disabled");
            if (scope!=null && !scope.active) return null;
            if (jobs.size()>=MAX_TASKS) throw new RejectedExecutionException("Plugin scheduler queue is full");
            do { nextId=nextId==Integer.MAX_VALUE ? 1 : nextId+1; } while(jobs.containsKey(nextId));
            var job=new Job(nextId,p,kind,sync,Math.max(0,period),action,scope,retired,result);
            jobs.put(job.id,job);
            if (kind==Kind.ASYNC) {
                job.submitted=period==0 ? workers.schedule(job::run,delay,unit) :
                        workers.scheduleAtFixedRate(job::run,delay,period,unit);
            } else enqueue(job,delay);
            return job;
        }
    }
    // A plugin can cache an executor during construction or onLoad. Scheduling
    // remains closed until enable, and disable removes the entire registration.
    void loading(Plugin p) { synchronized(lock) { mainExecutors.put(p,null); } }
    void enable(Plugin p) { synchronized(lock) { accepting.add(p); } }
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
            ++tick;
            while (!queue.isEmpty() && queue.peek().due<=tick) {
                if (batch==null) batch=new ArrayList<>();
                batch.add(queue.remove());
            }
        }
        if (batch==null) return;
        for (Job j:batch) {
            if (j.sync) j.run();
            else synchronized(lock) {
                if (!closed && j.state==ExecutionState.IDLE) j.submitted=workers.submit(j::run);
            }
        }
    }
    private void cancelAll(Plugin p,Kind filter) {
        synchronized(lock) {
            for (var j:new ArrayList<>(jobs.values()))
                if ((p==null || j.plugin==p) && (filter==null || j.kind==filter)) j.cancel();
        }
    }
    public void close() {
        synchronized(lock) {
            closed=true;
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
    public void cancelTask(int id) { synchronized(lock) { var j=jobs.get(id); if(j!=null) j.cancel(); } }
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
                return job.cancel()==CancelledState.CANCELLED_BY_CALLER;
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
            if (closed || (!accepting.contains(p) && !mainExecutors.containsKey(p)))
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
                    var state=j.cancel();
                    if (j.retired!=null && (state==CancelledState.CANCELLED_BY_CALLER ||
                            state==CancelledState.NEXT_RUNS_CANCELLED)) abandoned.add(j);
                }
            }
            for (var j:abandoned) {
                if (!j.plugin.isEnabled()) continue;
                try { PluginAccess.call(j.plugin,()->{j.retired.run();return null;}); }
                catch(Throwable t) { PluginAccess.error(j.plugin.getName()+" retired task",t); }
            }
        }
    }
}

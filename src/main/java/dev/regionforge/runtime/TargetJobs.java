package dev.regionforge.runtime;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Shared owner-side lifetime of explicitly requested jobs. Workers only see
 * detached state and its operator. Do not capture a job or a target in either.
 * Each kind of target has a separate quota within the overall clock budget.
 */
abstract class TargetJobs {
    private static final int LIMIT = 512;
    final Engine engine;
    final MinecraftServer server;
    private final LinkedHashMap<RegionMailbox.Promise,Job> jobs = new LinkedHashMap<>();
    private long moves, committed, retired, rejected, failed;
    long generation;
    private boolean clearing, ticking;
    @FunctionalInterface interface Validation { boolean valid(BooleanSupplier open); }
    private record Job(Supplier<RegionMailbox.Location<ResourceKey<Level>>> current,
                       int steps, RegionMailbox.Promise promise,
                       IndependentRegions<ResourceKey<Level>>.Resident<?> resident,
                       Validation validate, Runnable commit) {}

    TargetJobs(Engine engine, MinecraftServer server) {
        this.engine = engine;
        this.server = server;
    }

    final void owner() {
        if (Thread.currentThread() != server.getRunningThread())
            throw new IllegalStateException("Target routing requires the server owner");
    }

    abstract boolean configured();

    final boolean enabled() {
        return !clearing && engine.clockPolicy() && configured();
    }

    final <S> RegionTask schedule(Supplier<RegionMailbox.Location<ResourceKey<Level>>> current,
                                   int ticks, S initial, UnaryOperator<S> step, Consumer<S> commit) {
        return schedule(current,ticks,initial,step,null,commit);
    }

    final boolean full() { return jobs.size() >= LIMIT; }

    final RegionTask overloaded() {
        rejected++;
        var promise = new RegionMailbox.Promise();
        promise.finish(Outcome.OVERLOADED);
        return promise.task();
    }

    final RegionTask failed(Throwable error) {
        RegionMailbox.rethrowFatal(error);
        failed++;
        var promise = new RegionMailbox.Promise();
        promise.fail(error);
        return promise.task();
    }

    final <S> RegionTask schedule(Supplier<RegionMailbox.Location<ResourceKey<Level>>> current,
                                   int ticks, S initial, UnaryOperator<S> step,
                                   Validation validate, Consumer<S> commit) {
        if (!enabled()) return RegionMailbox.stopped();
        long before = generation;
        RegionMailbox.Location<ResourceKey<Level>> position;
        try { position = current.get(); }
        catch (Throwable ex) { return failed(ex); }
        if (generation != before || !enabled()) return RegionMailbox.stopped();
        var promise = new RegionMailbox.Promise();
        if (position == null) {
            promise.finish(Outcome.UNLOADED);
        } else {
            var resident = !full() ? engine.clocks.simulate(position,initial,step,ticks,promise).orElse(null) : null;
            if (resident == null) {
                rejected++;
                promise.finish(Outcome.OVERLOADED);
            } else {
                jobs.put(promise,new Job(current,ticks,promise,resident,validate,()->{
                    commit.accept(resident.snapshot().value());
                    committed++;
                }));
            }
        }
        return promise.task();
    }

    void tick() {
        owner();
        if (jobs.isEmpty() || ticking) return;
        ticking = true;
        try { tickOnce(); }
        finally { ticking = false; }
    }

    private void tickOnce() {
        if (!enabled()) { clear(); return; }
        // Recheck each live target right before servicing it: earlier callbacks
        // may move or remove another target, cancel jobs or change server mode.
        for (Job job : List.copyOf(jobs.values())) {
            if (!enabled()) break;
            var promise = job.promise();
            if (!jobs.containsKey(promise)) continue;
            var resident = job.resident();
            RegionMailbox.Location<ResourceKey<Level>> position;
            IndependentRegions.Snapshot<ResourceKey<Level>,?> result;
            try {
                position = promise.open() ? job.current().get() : null;
                result = resident.snapshot();
                // Never invoke a handler for a pending, failed or cancelled plan.
                // Validation may reenter the server and remove the target or
                // stop the clock. Leave the job cancellable until it returns.
                if (position != null && !result.attached() && result.failure() == null
                        && result.ticks() == job.steps() && job.validate() != null && jobs.containsKey(promise)) {
                    position = promise.open() && job.validate().valid(promise::open) && promise.open()
                            ? job.current().get() : null;
                }
            } catch (Throwable ex) {
                failValidation(job,ex);
                RegionMailbox.rethrowFatal(ex);
                continue;
            }
            if (!jobs.containsKey(promise)) continue;
            if (position != null && result.attached()) {
                if (resident.move(position)) moves++;
                continue;
            }
            jobs.remove(promise);
            resident.close();
            if (position == null) {
                retired++;
                promise.finish(Outcome.STALE);
            } else if (result.failure()!=null) {
                failed++;
                promise.fail(result.failure());
            } else if (result.ticks()!=job.steps()) {
                retired++;
                promise.finish(Outcome.STALE);
            } else promise.deliver(()->{
                try { job.commit().run(); }
                catch (Throwable ex) { failed++; throw ex; }
            },()->retired++);
        }
    }

    private void failValidation(Job job, Throwable error) {
        // A synchronous stop may already have retired and notified this job.
        if (jobs.remove(job.promise()) == null) return;
        job.resident().close();
        failed++;
        job.promise().fail(error);
    }

    void clear() {
        owner();
        // A target lookup may synchronously stop and reopen an empty clock.
        generation++;
        if (clearing || jobs.isEmpty()) return;
        clearing = true;
        try {
            var old = List.copyOf(jobs.values());
            jobs.clear();
            for (Job job : old) job.resident().close();
            for (Job job : old) job.promise().finish(Outcome.STOPPED);
        } finally { clearing = false; }
    }

    final String describe(String prefix, String clock, boolean movable) {
        owner();
        return clock + "=" + enabled() + " " + prefix + "Jobs=" + jobs.size()
                + (movable ? " " + prefix + "JobMoves=" + moves : "")
                + " " + prefix + "JobCommits=" + committed + " " + prefix + "JobRetired=" + retired
                + " " + prefix + "JobRejected=" + rejected + " " + prefix + "JobErrors=" + failed;
    }
}

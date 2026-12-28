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
    private boolean clearing;
    private record Job(Supplier<RegionMailbox.Location<ResourceKey<Level>>> current,
                       int steps, RegionMailbox.Promise promise,
                       IndependentRegions<ResourceKey<Level>>.Resident<?> resident, Runnable commit) {}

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
        if (!enabled()) return RegionMailbox.stopped();
        var promise = new RegionMailbox.Promise();
        RegionMailbox.Location<ResourceKey<Level>> position;
        try { position = current.get(); }
        catch (RuntimeException | AssertionError | LinkageError ex) {
            failed++;
            promise.fail(ex);
            return promise.task();
        }
        if (position == null) {
            promise.finish(Outcome.UNLOADED);
        } else {
            var resident = jobs.size() < LIMIT ? engine.clocks.simulate(position,initial,step,ticks,promise).orElse(null) : null;
            if (resident == null) {
                rejected++;
                promise.finish(Outcome.OVERLOADED);
            } else {
                jobs.put(promise,new Job(current,ticks,promise,resident,()->{
                    commit.accept(resident.snapshot().value());
                    committed++;
                }));
            }
        }
        return promise.task();
    }

    void tick() {
        owner();
        if (jobs.isEmpty()) return;
        if (!enabled()) { clear(); return; }
        // Recheck each live target right before servicing it: earlier callbacks
        // may move or remove another target, cancel jobs or change server mode.
        for (Job job : List.copyOf(jobs.values())) {
            if (!enabled()) break;
            var promise = job.promise();
            if (!jobs.containsKey(promise)) continue;
            var resident = job.resident();
            RegionMailbox.Location<ResourceKey<Level>> position;
            try {
                position = promise.open() ? job.current().get() : null;
            } catch (RuntimeException | AssertionError | LinkageError ex) {
                // A third-party lifecycle accessor may fail. Fail just its job.
                if (jobs.remove(promise) != null) {
                    resident.close();
                    failed++;
                    promise.fail(ex);
                }
                continue;
            }
            if (!jobs.containsKey(promise)) continue;
            var result = resident.snapshot();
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
                catch (RuntimeException | AssertionError | LinkageError ex) { failed++; throw ex; }
            });
        }
    }

    void clear() {
        owner();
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

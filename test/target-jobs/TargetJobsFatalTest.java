package dev.regionforge.runtime;

import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;

/**
 * Standalone JDK 17 test after the core tests. Compile this directory's Java
 * sources together with runtime/TargetJobs.java against build/test-classes.
 * Keep the owner and dimension stand-ins off the game classpath.
 */
public final class TargetJobsFatalTest extends TargetJobs {
    private static final class Fatal extends Error {}
    private int validations;

    private TargetJobsFatalTest(Engine engine) { super(engine,new MinecraftServer()); }
    @Override boolean configured() { return true; }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void raise(Throwable problem) throws T { throw (T) problem; }

    private void recoverable() throws InterruptedException {
        var at = new RegionMailbox.Location<>(new ResourceKey<Level>(),0,0);
        var marker = new Throwable("direct mod throwable");
        var commits = new ArrayList<String>();
        var calls = new ArrayList<String>();
        var lookup = schedule(()->{ calls.add("lookup"); raise(marker); return at; },1,"lookup",s->s,commits::add);
        var validation = schedule(()->at,1,"validation",s->s,open->{
            calls.add("validation");
            raise(marker);
            return true;
        },commits::add);
        var commit = schedule(()->at,1,"commit",s->s,v->{ calls.add(v); raise(marker); });
        var next = schedule(()->at,1,"next",s->s,commits::add);
        long start = System.nanoTime();
        while (engine.clocks.residents().attached() != 0 && System.nanoTime()-start < TimeUnit.SECONDS.toNanos(5))
            Thread.sleep(1);
        check(engine.clocks.residents().attached() == 0,"unfinished clock steps");
        tick();
        for (var bad : List.of(lookup,validation,commit)) {
            var result = bad.result().toCompletableFuture();
            check(result.isCompletedExceptionally() && !bad.cancel(),"open task after callback failure");
            try {
                result.join();
                throw new AssertionError("missing callback failure");
            } catch (CompletionException ex) {
                check(ex.getCause() == marker,"callback failure replaced");
            }
        }
        check(commits.equals(List.of("next")) && next.result().toCompletableFuture().getNow(null) == Outcome.COMMITTED,
                "lost or repeated sibling");
        tick();
        check(calls.equals(List.of("lookup","validation","commit")),"repeated or missing callback " + calls);
        String status = describe("block","blockEntityClocks",false);
        check(status.endsWith(" blockJobs=0 blockJobCommits=1 blockJobRetired=0 blockJobRejected=0 blockJobErrors=3"),status);
    }

    private void run() throws InterruptedException {
        var at = new RegionMailbox.Location<>(new ResourceKey<Level>(),0,0);
        var marker = new Fatal();
        var commits = new ArrayList<String>();
        var notifications = new ArrayList<String>();
        // A mod can synchronously turn clocks off and back on while we look
        // up a live target. Nothing from the old generation may be admitted.
        var revoked = schedule(()->{ clear(); return at; },1,"revoked",s->s,commits::add);
        check(revoked.result().toCompletableFuture().getNow(null) == Outcome.STOPPED,
                "cleared generation admitted during owner lookup");
        check(engine.clocks.residents().attached() == 0 && commits.isEmpty(),"revoked work reached the clock");
        var bad = schedule(()->at,1,"bad",s->s,open->{
            if (++validations == 1) throw marker;
            return true; // Retrying this validation would now deliver a bad result.
        },commits::add);
        // describe() also enforces owner affinity. Only the survivor may still be registered.
        bad.result().whenComplete((value,error)->notifications.add(describe("block","blockEntityClocks",false)));
        var next = schedule(()->at,1,"next",s->s,commits::add);

        // Both real clock steps must have retired before the first owner pass.
        long start = System.nanoTime();
        while (engine.clocks.residents().attached() != 0 && System.nanoTime()-start < TimeUnit.SECONDS.toNanos(5))
            Thread.sleep(1);
        check(engine.clocks.residents().ticks() == 2,"clock steps did not finish");
        try {
            tick();
            throw new AssertionError("fatal validation was swallowed");
        } catch (Fatal thrown) {
            check(thrown == marker,"fatal error was replaced");
        }
        var result = bad.result().toCompletableFuture();
        check(result.isCompletedExceptionally(),"fatal validation left the ticket open");
        try {
            result.join();
            throw new AssertionError("missing validation failure");
        } catch (CompletionException ex) {
            check(ex.getCause() == marker,"listener received a different failure");
        }
        check(!bad.cancel() && commits.isEmpty(),"fatal pass continued delivery");
        check(notifications.size() == 1 && notifications.get(0).contains(" blockJobs=1 "),
                "failed job still registered during notification " + notifications);
        check(!next.result().toCompletableFuture().isDone(),"later job was discarded");
        tick();
        tick();
        check(validations == 1 && notifications.size() == 1,"validation or notification repeated");
        check(commits.equals(List.of("next")) && next.result().toCompletableFuture().getNow(null) == Outcome.COMMITTED,
                "wrong commits after recovery " + commits);
        String status = describe("block","blockEntityClocks",false);
        check(status.contains(" blockJobs=0 ") && status.endsWith(" blockJobErrors=1"),status);
    }

    private void deliveryAccounting() throws InterruptedException {
        var at = new RegionMailbox.Location<>(new ResourceKey<Level>(),0,0);
        var marker = new InternalError("target commit");
        var calls = new ArrayList<String>();
        var notifications = new ArrayList<String>();
        var cancelled = new RegionTask[1];
        boolean[] validated = {false};
        cancelled[0] = schedule(()->{
            // Return a valid position even when cancellation wins during the final lookup.
            if (validated[0]) calls.add("cancel="+cancelled[0].cancel());
            return at;
        },1,"unexpected",s->s,open->{
            calls.add("validate");
            validated[0] = true;
            return true;
        },calls::add);
        var fatal = schedule(()->at,1,"fatal",s->s,v->{ calls.add(v); throw marker; });
        var next = schedule(()->at,1,"next",s->s,calls::add);
        for (var job : List.of(cancelled[0],fatal,next)) {
            job.result().whenComplete((value,error)->notifications.add(
                    (error == null ? value.name() : "ERROR")+" "+describe("block","blockEntityClocks",false)));
        }

        long start = System.nanoTime();
        while (engine.clocks.residents().attached() != 0 && System.nanoTime()-start < TimeUnit.SECONDS.toNanos(5))
            Thread.sleep(1);
        check(engine.clocks.residents().attached() == 0,"unfinished accounting steps");
        try {
            tick();
            throw new AssertionError("fatal commit was swallowed");
        } catch (InternalError thrown) {
            check(thrown == marker,"fatal commit was replaced");
        }
        check(cancelled[0].result().toCompletableFuture().getNow(null) == Outcome.CANCELLED &&
                !cancelled[0].cancel(),"lost final lookup cancellation");
        var failure = fatal.result().toCompletableFuture();
        check(failure.isCompletedExceptionally() && !fatal.cancel(),"fatal commit left the ticket open");
        try {
            failure.join();
            throw new AssertionError("missing commit failure");
        } catch (CompletionException ex) {
            check(ex.getCause() == marker,"ticket received a different commit failure");
        }
        check(!next.result().toCompletableFuture().isDone(),"fatal pass continued delivery");
        String interrupted = describe("block","blockEntityClocks",false);
        tick();
        tick();
        check(calls.equals(List.of("validate","cancel=true","fatal","next")) &&
                next.result().toCompletableFuture().getNow(null) == Outcome.COMMITTED,"wrong deliveries "+calls);

        // Compare all three observations together so a missed retirement cannot hide a missed error.
        String cancelledStatus = "blockEntityClocks=true blockJobs=2 blockJobCommits=0 blockJobRetired=1 blockJobRejected=0 blockJobErrors=0";
        String fatalStatus = "blockEntityClocks=true blockJobs=1 blockJobCommits=0 blockJobRetired=1 blockJobRejected=0 blockJobErrors=1";
        String finalStatus = "blockEntityClocks=true blockJobs=0 blockJobCommits=1 blockJobRetired=1 blockJobRejected=0 blockJobErrors=1";
        String settled = describe("block","blockEntityClocks",false);
        check(notifications.equals(List.of("CANCELLED "+cancelledStatus,"ERROR "+fatalStatus,"COMMITTED "+finalStatus))
                && interrupted.equals(fatalStatus) && settled.equals(finalStatus),
                "target delivery accounting "+notifications+" interrupted="+interrupted+" settled="+settled);
    }

    public static void main(String[] args) throws InterruptedException {
        try (var clocks = new IndependentRegions<ResourceKey<Level>>(1,4,8,8,Thread.currentThread().getThreadGroup())) {
            new TargetJobsFatalTest(new Engine(clocks)).run();
            new TargetJobsFatalTest(new Engine(clocks)).recoverable();
            new TargetJobsFatalTest(new Engine(clocks)).deliveryAccounting();
        }
        System.out.println("PASS admission rejects cleared generations and fatal validation retires once");
        System.out.println("PASS direct Throwable isolated at target lookup, validation and commit");
        System.out.println("PASS final lookup cancellation and fatal commit counted exactly once");
    }
}

final class Engine {
    final IndependentRegions<ResourceKey<Level>> clocks;
    Engine(IndependentRegions<ResourceKey<Level>> clocks) { this.clocks = clocks; }
    boolean clockPolicy() { return true; }
}

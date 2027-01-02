package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/**
 * A bounded prefix of a single native flush. One lane owns each file until
 * all its writes finish. Only the calling mailbox publishes results, in
 * original submission order. No submission is retried after it can touch disk.
 */
public final class FlushGroup implements AutoCloseable {
    public static final int LIMIT=32;
    @FunctionalInterface public interface Operation { void write() throws Exception; }
    public record Write(long region, Operation action, Consumer<Throwable> complete) {
        public Write { Objects.requireNonNull(action); Objects.requireNonNull(complete); }
    }
    private final int width;
    // One lane is the submitting mailbox, so a fixed executor alone does
    // not bound the total number of concurrent file operations.
    private final AtomicBoolean draining=new AtomicBoolean();
    private final ThreadPoolExecutor workers;
    private final LongAdder batches=new LongAdder(), chunks=new LongAdder(), errors=new LongAdder();
    private final LongAdder inline=new LongAdder();
    private final AtomicInteger active=new AtomicInteger(), peak=new AtomicInteger();

    public FlushGroup(int width, ThreadGroup group) {
        this(width,new WorkerThreads("RegionForge-Store",group));
    }
    FlushGroup(int width, ThreadFactory factory) {
        if (width<1 || width>4) throw new IllegalArgumentException("Invalid flush width");
        this.width=width;
        int count=Math.max(1,width-1);
        // Start at most three helpers lazily, then keep them until close. If
        // the last idle helper can retire just as a lane is enqueued, a failed
        // replacement may strand an accepted write outside execute()'s catch.
        workers=new ThreadPoolExecutor(count,count,0L,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(count*2),
                job->Objects.requireNonNull(factory.newThread(job),"No file writer"),new ThreadPoolExecutor.AbortPolicy());
    }
    public boolean healthy() { return width>1 && !workers.isShutdown() && errors.sum()==0; }
    public boolean available() { return healthy() && !draining.get(); }
    public String status() {
        return "writeBatches="+batches.sum()+" chunksWritten="+chunks.sum()+" writePeak="+peak.get()
                +" writeInline="+inline.sum()+" writeErrors="+errors.sum();
    }

    /** False leaves the queue untouched, so the original store can proceed. */
    public boolean run(List<Write> input,Runnable claim) {
        if (input.size()<2 || input.size()>LIMIT || !draining.compareAndSet(false,true)) return false;
        try { return healthy() && drain(input,claim); }
        finally { draining.set(false); }
    }
    private boolean drain(List<Write> input,Runnable claim) {
        var writes=List.copyOf(input);
        var groups=new LinkedHashMap<Long,List<Integer>>();
        for (int i=0;i<writes.size();i++)
            groups.computeIfAbsent(writes.get(i).region(),k->new ArrayList<>()).add(i);
        if (groups.size()<2) return false;
        var files=new ArrayList<>(groups.values());
        files.sort(Comparator.<List<Integer>>comparingInt(List::size).reversed());
        var lanes=new ArrayList<List<Integer>>();
        for (int i=0;i<Math.min(width,files.size());i++) lanes.add(new ArrayList<>());
        for (var file:files) {
            var lane=lanes.get(0);
            for (var other:lanes) if (other.size()<lane.size()) lane=other;
            lane.addAll(file);
        }
        var failures=new Throwable[writes.size()];
        // A saturated ForkJoin mailbox can reject a compensating worker in
        // CompletableFuture.join(). Claimed writes must still reach every reply.
        var finished=new CountDownLatch(lanes.size());
        // Prepare every lane before removing anything from the mailbox.
        // A failed worker launch may leave a task enqueued. The mailbox and
        // the worker must never both write the same file.
        class Lane implements Runnable {
            final List<Integer> batch;
            final AtomicBoolean started=new AtomicBoolean();
            Lane(List<Integer> batch) { this.batch=batch; }
            @Override public void run() {
                if (!started.compareAndSet(false,true)) return;
                peak.accumulateAndGet(active.incrementAndGet(),Math::max);
                try {
                    for (int j=0;j<batch.size();j++) {
                        int index=batch.get(j);
                        try { writes.get(index).action().write(); }
                        catch (Throwable failure) { failures[index]=failure; errors.increment(); }
                    }
                } finally {
                    active.decrementAndGet();
                    finished.countDown();
                }
            }
        }
        var tasks=new ArrayList<Lane>(lanes.size());
        for (var lane:lanes) tasks.add(new Lane(lane));
        claim.run();
        batches.increment();
        chunks.add(writes.size());
        Error fatal=null;
        boolean fallback=false;
        for (int i=tasks.size()-1;i>=0;i--) {
            var task=tasks.get(i);
            if (i>0) {
                if (!fallback) {
                    try { workers.execute(task); continue; }
                    catch (Throwable failure) {
                        // A closing pool can reject the submission. A factory
                        // can also fail before or after a queue insertion.
                        workers.remove(task);
                        if (!(failure instanceof RejectedExecutionException && workers.isShutdown()))
                            errors.increment();
                        if (failure instanceof Error severe) fatal=severe;
                        fallback=true;
                    }
                }
                inline.increment();
            }
            task.run();
        }
        boolean interrupted=false;
        for (;;) {
            try { finished.await(); break; }
            catch (InterruptedException e) { interrupted=true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
        RuntimeException problem=null;
        for (int i=0;i<failures.length;i++) {
            var error=failures[i];
            if (error instanceof Error severe && fatal==null) fatal=severe;
            try { writes.get(i).complete().accept(error); }
            catch (Error ex) { errors.increment(); if (fatal==null) fatal=ex; }
            catch (Throwable ex) {
                errors.increment();
                if (problem==null) problem=ex instanceof RuntimeException re ? re
                        : new CompletionException("Flush notification failed",ex);
            }
        }
        if (fatal!=null) throw fatal;
        if (problem!=null) throw problem;
        return true;
    }
    @Override public void close() {
        workers.shutdown();
        boolean interrupted=false;
        while (!workers.isTerminated()) {
            try { workers.awaitTermination(1,TimeUnit.SECONDS); }
            catch (InterruptedException ex) { interrupted=true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}

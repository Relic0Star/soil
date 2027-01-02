package dev.soil.contract;

import java.util.*;
import java.util.concurrent.*;

/**
 * One owner per Forge server. Only the owner ever sees a native level or ticket.
 * Returning a future must not pump the server task queue or wait for generation.
 * Public callers receive independent views; cancelling one cannot drop a shared
 * ticket. The outer plugin queue also limits the number of outstanding views.
 */
public final class ChunkRequests<K> implements AutoCloseable {
    public interface Driver<K> {
        boolean valid(K key);
        boolean ready(K key);
        /** Inspect the save without generating terrain. The future contains data only. */
        CompletableFuture<Boolean> stored(K key);
        void acquire(K key);
        void release(K key);
        void failure(K key,RuntimeException failure);
    }
    public static final int TIMEOUT=600, MAX_HOLD=40, TICKET_TIMEOUT=TIMEOUT+MAX_HOLD+20;
    private static final int CAPACITY=128, MAX_LOADING=2;
    private static final class Load<K> {
        final K key;
        final CompletableFuture<Boolean> result=new CompletableFuture<>();
        final long deadline;
        int hold;
        boolean allowed;
        CompletableFuture<Boolean> lookup;
        boolean acquired;
        long releaseAt;
        Load(K key,long deadline,int hold,boolean generate) {
            allowed=generate;
            this.key=key;
            this.deadline=deadline;
            this.hold=hold;
        }
    }
    private final Map<K,Load<K>> loads=new LinkedHashMap<>();
    // A timed-out caller cannot free native IO capacity until that read
    // actually settles. Otherwise repeated timeouts could flood the IO worker.
    private final List<CompletableFuture<Boolean>> reads=new ArrayList<>(MAX_LOADING);
    private long checked,absent;
    private final Driver<K> driver;
    private final Thread owner=Thread.currentThread();
    private long tick,queued,shared,completed,timedOut,rejected,failed,released,releaseErrors;
    private int loading;
    private boolean closed;
    public ChunkRequests(Driver<K> driver) { this.driver=Objects.requireNonNull(driver); }
    private void owner() {
        if (Thread.currentThread()!=owner) throw new IllegalStateException("Not the chunk request owner");
    }
    public CompletableFuture<Boolean> request(K key,boolean generate,int hold) {
        owner();
        Objects.requireNonNull(key);
        if (hold<1 || hold>MAX_HOLD) throw new IllegalArgumentException("Invalid chunk handover time");
        if (closed) return CompletableFuture.failedFuture(new RejectedExecutionException("Chunk requests stopped"));
        var prior=loads.get(key);
        if (prior!=null && !prior.result.isDone()) {
            shared++;
            prior.hold=Math.max(prior.hold,hold);
            prior.allowed|=generate;
            return prior.result.copy();
        }
        try {
            if (!driver.valid(key)) return CompletableFuture.failedFuture(new IllegalStateException("World unavailable"));
            if (driver.ready(key)) return CompletableFuture.completedFuture(true);
        } catch (RuntimeException failure) {
            failed++;
            driver.failure(key,failure);
            return CompletableFuture.failedFuture(failure);
        }
        if (prior!=null || loads.size()>=CAPACITY) {
            rejected++;
            return CompletableFuture.failedFuture(new RejectedExecutionException("Chunk request unavailable"));
        }
        var load=new Load<>(key,tick+TIMEOUT,hold,generate);
        loads.put(key,load);
        queued++;
        return load.result.copy();
    }

    public void tick() {
        owner();
        tick++;
        if (!reads.isEmpty()) reads.removeIf(CompletableFuture::isDone);
        if (loads.isEmpty()) return;
        // A synchronous completion can submit more work or stop the server. Do not
        // walk a live iterator across plugin code, or admit newly submitted work.
        var batch=List.copyOf(loads.values());
        Load<K> next=null,probe=null;
        for (var load:batch) {
            if (closed) return;
            if (load.result.isDone()) {
                if (tick>=load.releaseAt) {
                    loads.remove(load.key);
                    release(load);
                }
                continue;
            }
            if (tick>=load.deadline) {
                timedOut++;
                abort(load,new TimeoutException("Chunk request timed out"));
                continue;
            }
            try {
                if (!driver.valid(load.key)) {
                    failed++;
                    abort(load,new IllegalStateException("World unavailable"));
                } else if (driver.ready(load.key)) {
                    if (load.acquired) {
                        loading--;
                        load.releaseAt=tick+load.hold;
                    } else loads.remove(load.key);
                    completed++;
                    load.result.complete(true);
                } else if (!load.acquired) {
                    if (!load.allowed) {
                        if (load.lookup==null) {
                            if (probe==null) probe=load;
                            continue;
                        }
                        if (!load.lookup.isDone()) continue;
                        // Poll on the owner so no IO completion touches a world,
                        // delivers a plugin callback or admits a native ticket.
                        if (!load.lookup.getNow(false)) {
                            loads.remove(load.key);
                            absent++;
                            load.result.complete(false);
                            continue;
                        }
                        load.allowed=true;
                    }
                    if (next==null) next=load;
                }
            } catch (RuntimeException failure) {
                failed++;
                driver.failure(load.key,failure);
                abort(load,failure);
            }
        }
        if (!closed && probe!=null && !probe.allowed && reads.size()<MAX_LOADING) {
            try {
                probe.lookup=Objects.requireNonNull(driver.stored(probe.key));
                reads.add(probe.lookup);
                checked++;
            } catch (RuntimeException failure) {
                failed++;
                driver.failure(probe.key,failure);
                abort(probe,failure);
            }
        }
        if (closed || next==null || loading>=MAX_LOADING) return;
        next.acquired=true;
        loading++;
        try { driver.acquire(next.key); }
        catch (RuntimeException failure) {
            failed++;
            driver.failure(next.key,failure);
            abort(next,failure);
        }
    }
    private void abort(Load<K> load,Throwable failure) {
        loads.remove(load.key);
        if (load.acquired) {
            loading--;
            release(load);
        }
        load.result.completeExceptionally(failure);
    }
    private void release(Load<K> load) {
        if (!load.acquired) return;
        load.acquired=false;
        try { driver.release(load.key); released++; }
        catch (RuntimeException failure) {
            releaseErrors++;
            driver.failure(load.key,failure);
        }
    }
    public int pending() { owner();return loads.size(); }
    public String describe() {
        owner();
        return "asyncChunks queued="+queued+" shared="+shared+" loading="+loading+" retained="+loads.size()
                +" completed="+completed+" timedOut="+timedOut+" rejected="+rejected+" failed="+failed
                +" released="+released+" releaseErrors="+releaseErrors
                +" checked="+checked+" absent="+absent+" reading="+reads.size();
    }
    @Override public void close() {
        owner();
        if (closed) return;
        closed=true;
        var remaining=List.copyOf(loads.values());
        loads.clear();
        reads.clear();
        loading=0;
        for (var load:remaining) {
            release(load);
            load.result.cancel(false);
        }
    }
}

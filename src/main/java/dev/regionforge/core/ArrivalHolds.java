package dev.regionforge.core;

import java.util.*;

/**
 * Server thread only. A group of teleports can lose its vanilla arrival tickets
 * before the player ticket queue covers the new views. Hold only destinations
 * already requested by the game, never scan players or create new destinations.
 */
public final class ArrivalHolds<K> implements AutoCloseable {
    public static final int THRESHOLD=4, LIMIT=16, HOLD=60;
    public static final int TICKET_TIMEOUT=HOLD+LIMIT+20;
    public interface Driver<K> {
        boolean eligible(K key);
        void acquire(K key);
        void release(K key);
        void failure(K key,RuntimeException error);
    }
    public record Snapshot(int candidates,int held,long bursts,long accepted,long released,long failed,long releaseErrors) {
        public String describe() {
            return "arrivals candidates="+candidates+" held="+held+" limit="+LIMIT+" holdTicks="+HOLD
                    +" bursts="+bursts+" accepted="+accepted+" released="+released
                    +" failed="+failed+" releaseErrors="+releaseErrors;
        }
    }
    private final Driver<K> driver;
    private final Set<K> candidates=new LinkedHashSet<>();
    private final Map<K,Long> held=new LinkedHashMap<>();
    private long clock,bursts,accepted,released,failed,releaseErrors;
    private boolean group,closed,unhealthy;
    public ArrivalHolds(Driver<K> driver) { this.driver=Objects.requireNonNull(driver); }
    public boolean healthy() { return !unhealthy && !closed; }
    public void observe(K key) {
        if (!healthy() || held.size()>=LIMIT || held.containsKey(key) || candidates.contains(key)) return;
        try {
            if (!driver.eligible(key)) return;
        } catch (RuntimeException error) {
            stop(key,error);
            return;
        }
        if (group) {
            acquire(key);
            return;
        }
        candidates.add(key);
        if (candidates.size()<THRESHOLD) return;
        group=true;
        bursts++;
        // Transfer the small batch before calling the driver. A failed acquire
        // clears all held tickets, including a possibly partial native insert.
        var batch=List.copyOf(candidates);
        candidates.clear();
        for (K candidate:batch) {
            if (!healthy() || held.size()>=LIMIT) break;
            acquire(candidate);
        }
    }
    private void acquire(K key) {
        if (held.putIfAbsent(key,clock+HOLD)!=null) return;
        try {
            driver.acquire(key);
            accepted++;
        } catch (RuntimeException error) {
            // A ticket may have reached the native map before acquisition
            // failed. Roll it back, but never count it as an accepted hold.
            held.remove(key);
            try { stop(key,error); }
            finally { release(key,false); }
        }
    }
    private void stop(K key,RuntimeException error) {
        failed++;
        unhealthy=true;
        try { driver.failure(key,error); }
        finally { reset(); }
    }
    public void tick() {
        clock++;
        group=false;
        if (!candidates.isEmpty()) candidates.clear();
        if (held.isEmpty()) return;
        // Ordered by admission. Do not let a simultaneous expiry create
        // another burst when players have already left the destination.
        var first=held.entrySet().iterator().next();
        if (clock<first.getValue()) return;
        K key=first.getKey();
        held.remove(key);
        release(key,true);
        if (unhealthy) reset();
    }
    private void release(K key,boolean acceptedHold) {
        try {
            driver.release(key);
            if (acceptedHold) released++;
        } catch (RuntimeException error) {
            releaseErrors++;
            unhealthy=true;
            driver.failure(key,error);
        }
    }
    public void reset() {
        candidates.clear();
        group=false;
        if (held.isEmpty()) return;
        var remaining=List.copyOf(held.keySet());
        held.clear();
        for (K key:remaining) release(key,true);
    }
    @Override public void close() { closed=true;reset(); }
    public Snapshot snapshot() {
        return new Snapshot(candidates.size(),held.size(),bursts,accepted,released,failed,releaseErrors);
    }
}

package dev.soil.runtime;

import dev.soil.contract.ChunkRequests;
import java.util.*;
import java.util.concurrent.*;

public final class ChunkRequestsTest {
    private static int checks;
    private static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }
    private static final class Driver implements ChunkRequests.Driver<Integer> {
        final Set<Integer> live=new LinkedHashSet<>(),ready=new HashSet<>(),gone=new HashSet<>();
        final List<Integer> calls=new ArrayList<>(),drops=new ArrayList<>();
        final Map<Integer,CompletableFuture<Boolean>> lookups=new HashMap<>();
        int errors;
        public CompletableFuture<Boolean> stored(Integer key) {
            check(!lookups.containsKey(key),"deduplicate disk requests");
            var result=new CompletableFuture<Boolean>();
            lookups.put(key,result);
            return result;
        }
        public boolean valid(Integer k) { return !gone.contains(k); }
        public boolean ready(Integer k) {
            if (k==81 && live.contains(k)) throw new IllegalStateException("readiness");
            return ready.contains(k);
        }
        public void acquire(Integer k) {
            check(live.add(k),"no duplicate ticket");
            calls.add(k);
            if (k==80) throw new IllegalStateException("partially acquired");
        }
        public void release(Integer k) {
            check(live.remove(k),"one release for each ticket");
            drops.add(k);
            if (k==82) throw new IllegalStateException("removing");
        }
        public void failure(Integer k,RuntimeException failure) { errors++; }
    }
    private static void progress() {
        var d=new Driver();
        var q=new ChunkRequests<>(d);
        d.ready.add(-1);
        check(q.request(-1,false,2).join(),"resident no-generate query");
        var absent=q.request(0,false,2);
        check(!absent.isDone(),"unloaded queries must check the save");
        q.tick();
        d.lookups.get(0).complete(false);
        q.tick();
        check(!absent.join(),"never generate a missing chunk when disabled");
        check(q.pending()==0 && d.calls.isEmpty(),"fast paths issue no tickets");
        var first=q.request(1,true,2);
        var peer=q.request(1,true,2);
        check(!first.isDone() && !peer.isDone() && d.calls.isEmpty(),"the caller never waits for Forge");
        check(first.cancel(false) && !peer.isDone(),"one observer cannot cancel another");
        var delayed=q.request(2,true,40);
        var third=q.request(3,true,2);
        var fourth=q.request(4,true,2);
        q.tick();
        check(d.calls.equals(List.of(1)),"one native start per tick");
        q.tick();q.tick();
        check(d.calls.equals(List.of(1,2)),"two native requests at most");
        d.ready.add(1);
        q.tick();
        check(peer.join() && !delayed.isDone() && d.calls.equals(List.of(1,2,3)),"advance as loads finish");
        check(d.live.contains(1),"completion callbacks run with the chunk resident");
        q.tick();q.tick();
        check(!d.live.contains(1),"normal chunk ticket released");
        d.ready.add(2);
        q.tick();
        check(delayed.join() && d.calls.equals(List.of(1,2,3,4)),"async teleport ready");
        for(int i=0;i<39;i++) q.tick();
        check(d.live.contains(2),"handover grace");
        q.tick();
        check(!d.live.contains(2),"teleport grace bounded");
        q.close();
        check(third.isCompletedExceptionally() && fourth.isCompletedExceptionally(),"close settles active requests");
        check(q.pending()==0 && d.live.isEmpty(),"close cleanup");
    }
    private static void boundsAndTimeouts() {
        var d=new Driver();
        var q=new ChunkRequests<>(d);
        var all=new ArrayList<CompletableFuture<Boolean>>();
        for(int i=0;i<128;i++) all.add(q.request(1000+i,true,2));
        check(q.request(1000,true,2).isDone()==false,"join an existing load at capacity");
        check(q.request(2000,true,2).isCompletedExceptionally(),"bounded host queue");
        for(int i=0;i<ChunkRequests.TIMEOUT+2;i++) q.tick();
        check(all.stream().allMatch(CompletableFuture::isCompletedExceptionally),"timeout includes queue wait");
        check(d.calls.equals(List.of(1000,1001)) && d.live.isEmpty() && q.pending()==0,"never acquire after timeout");
        check(q.describe().contains("timedOut=128"),"timeouts observable");
        q.close();
        check(q.request(0,true,2).isCompletedExceptionally(),"stopped host rejects requests");
    }
    private static void failures() {
        var d=new Driver();
        var q=new ChunkRequests<>(d);
        var acquire=q.request(80,true,2);
        var probe=q.request(81,true,2);
        var brokenRelease=q.request(82,true,2);
        var gone=q.request(83,true,2);
        for(int i=0;i<5;i++) q.tick();
        d.ready.add(82);
        d.gone.add(83);
        for(int i=0;i<5;i++) q.tick();
        check(acquire.isCompletedExceptionally() && probe.isCompletedExceptionally(),"report native failures");
        check(brokenRelease.join() && gone.isCompletedExceptionally(),"abort on dimension replacement");
        check(d.errors==3 && q.pending()==0 && d.live.isEmpty(),"compensate partial acquisition and release failure");
        q.close();
    }
    private static void reentrant() {
        var d=new Driver();
        var q=new ChunkRequests<>(d);
        var first=q.request(1,true,2);
        var second=q.request(2,true,2);
        q.tick();q.tick();
        var action=first.thenRun(()->{
            check(d.live.contains(1),"owner callback before release");
            q.request(3,true,2);
            q.close();
        });
        d.ready.add(1);d.ready.add(2);
        q.tick();q.tick();
        check(action.isDone()&&!action.isCompletedExceptionally()&&first.join(),"successful callback can stop the queue");
        check(second.isCompletedExceptionally()&&d.live.isEmpty()&&d.calls.equals(List.of(1,2)),"no work after stop");
        q.close();
    }
    private static void stored() {
        var d=new Driver();
        var q=new ChunkRequests<>(d);
        var disk=q.request(25,false,2);
        var peer=q.request(25,false,2);
        var missing=q.request(26,false,2);
        var other=q.request(27,false,2);
        check(!disk.isDone()&&!missing.isDone()&&d.lookups.isEmpty(),"disk requests do not wait on the caller");
        q.tick();
        check(d.lookups.size()==1,"at most one disk start per tick");
        q.tick();q.tick();
        check(d.lookups.size()==2&&d.live.isEmpty(),"cap outstanding reads and avoid generation");
        var owner=Thread.currentThread();
        var delivery=disk.thenApply(ok->ok&&Thread.currentThread()==owner);
        CompletableFuture.runAsync(()->d.lookups.get(25).complete(true)).join();
        check(!disk.isDone()&&d.calls.isEmpty(),"IO completion does not enter native state");
        q.tick();
        check(d.calls.equals(List.of(25))&&d.lookups.size()==3,"ticket after FULL proof");
        d.lookups.get(26).complete(false);
        d.ready.add(25);
        q.tick();
        check(delivery.join()&&peer.join()&&!missing.join(),"stored, shared and absent results");
        d.lookups.get(27).completeExceptionally(new IllegalStateException("file read"));
        q.tick();q.tick();
        check(other.isCompletedExceptionally()&&q.pending()==0&&d.calls.size()==1,"storage error is not a miss");
        check(d.drops.equals(List.of(25)),"one temporary ticket");
        var promoted=q.request(28,false,2);
        q.tick();
        var positive=q.request(28,true,2);
        q.tick();
        check(d.calls.equals(List.of(25,28)),"explicit generation can proceed during a lookup");
        d.lookups.get(28).complete(false);
        d.ready.add(28);
        q.tick();
        check(promoted.join()&&positive.join(),"late miss cannot undo a loaded chunk");
        var gone=q.request(29,false,2);
        q.tick();
        d.gone.add(29);
        d.lookups.get(29).complete(true);
        q.tick();
        check(gone.isCompletedExceptionally()&&!d.live.contains(29),"discard stale world after read");
        var abandoned=q.request(30,false,2);
        q.tick();q.close();
        d.lookups.get(30).complete(true);
        q.tick();
        check(abandoned.isCompletedExceptionally()&&d.live.isEmpty(),"no late ticket after shutdown");
    }
    private static void stalledDisk() {
        var d=new Driver();
        var q=new ChunkRequests<>(d);
        var one=q.request(31,false,2);
        var two=q.request(32,false,2);
        for(int i=0;i<=ChunkRequests.TIMEOUT;i++)q.tick();
        check(one.isCompletedExceptionally()&&two.isCompletedExceptionally(),"timeout also covers storage");
        var next=q.request(33,false,2);
        var known=q.request(34,true,2);
        q.tick();q.tick();
        check(d.lookups.size()==2&&d.live.contains(34),"stalled IO stays bounded without blocking generation");
        d.lookups.get(31).complete(true);
        q.tick();
        check(d.lookups.size()==3&&!d.live.contains(31),"late read only returns capacity");
        d.lookups.get(33).complete(false);
        d.ready.add(34);
        q.tick();
        check(!next.join()&&known.join(),"new requests make progress");
        q.close();
    }
    public static void main(String[] args) {
        stored();
        stalledDisk();
        progress();
        boundsAndTimeouts();
        failures();
        reentrant();
        System.out.println("PASS "+checks+" owner-thread chunk request checks");
    }
}

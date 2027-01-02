package dev.regionforge.core;

import java.util.*;

final class ArrivalHoldsTest {
    private int checks;
    private void check(boolean ok,String why) {
        if (!ok) throw new AssertionError(why);
        checks++;
    }
    private final class Driver implements ArrivalHolds.Driver<Integer> {
        final Set<Integer> active=new LinkedHashSet<>(), covered=new HashSet<>();
        final List<Integer> releases=new ArrayList<>();
        int errors;
        public boolean eligible(Integer key) { return !covered.contains(key); }
        public void acquire(Integer key) {
            check(active.add(key),"native ticket unique");
            if (key==81) throw new IllegalStateException("after native insert");
        }
        public void release(Integer key) {
            check(active.remove(key),"released exactly once");
            releases.add(key);
            if (key==82) throw new IllegalStateException("native removal");
        }
        public void failure(Integer key,RuntimeException error) { errors++; }
    }
    int run() {
        smallMoves();
        fullBatch();
        repeatAndStop();
        errors();
        return checks;
    }
    private void smallMoves() {
        var d=new Driver();
        var h=new ArrivalHolds<>(d);
        for (int tick=0;tick<100;tick++) {
            for (int i=0;i<60;i++) h.observe(tick*100+i%3);
            check(d.active.isEmpty() && h.snapshot().candidates()==3,"separate ticks cannot trigger a burst");
            h.tick();
            check(h.snapshot().candidates()==0,"old observations dropped");
        }
        d.covered.add(1);
        for(int i=1;i<=4;i++) h.observe(i);
        check(d.active.isEmpty(),"a prepared destination is not counted");
        h.observe(5);
        check(d.active.equals(Set.of(2,3,4,5)),"only distinct uncovered destinations");
        h.reset();
        check(d.active.isEmpty() && h.snapshot().released()==4,"manual reset");
    }
    private void fullBatch() {
        var d=new Driver();var h=new ArrivalHolds<>(d);
        for(int i=0;i<5000;i++) h.observe(i/4);
        check(h.snapshot().held()==16 && h.snapshot().bursts()==1 && d.active.size()==16,"server cap");
        check(h.snapshot().candidates()==0,"bounded input memory");
        for(int i=1;i<ArrivalHolds.HOLD;i++) {
            h.tick();
            for(int j=0;j<20;j++)h.observe(j);
            check(d.active.size()==16 && h.snapshot().accepted()==16,"repeats do not renew");
        }
        for(int i=0;i<16;i++){
            h.tick();
            check(d.releases.equals(java.util.stream.IntStream.range(0,i+1).boxed().toList()),
                    "one timed release per tick in admission order");
        }
        check(d.active.isEmpty() && h.snapshot().held()==0,"every held destination retired");
        check(ArrivalHolds.TICKET_TIMEOUT>ArrivalHolds.HOLD+ArrivalHolds.LIMIT,"native expiry is a backstop");
    }
    private void repeatAndStop() {
        var d=new Driver();var h=new ArrivalHolds<>(d);
        for(int i=0;i<8;i++)h.observe(i);
        h.tick();
        for(int i=7;i<16;i++)h.observe(i);
        check(h.snapshot().bursts()==2 && h.snapshot().accepted()==16,"two distinct batches");
        h.reset();
        check(d.active.isEmpty() && h.snapshot().released()==16,"stop drains all immediately");
        h.observe(1);h.observe(2);h.observe(3);
        h.reset();h.observe(4);
        check(d.active.isEmpty(),"mode change discards incomplete burst");
        for(int i=5;i<9;i++)h.observe(i);
        h.close();h.close();
        for(int i=0;i<20;i++)h.observe(i);
        check(d.active.isEmpty() && h.snapshot().released()==21 && h.snapshot().held()==0,"close is final");
    }
    private void errors() {
        var d=new Driver();var h=new ArrivalHolds<>(d);
        for(int i=78;i<=81;i++) h.observe(i);
        check(!h.healthy() && d.active.isEmpty() && d.errors==1 && h.snapshot().failed()==1,
                "partial insert recovered and feature suspended");
        check(h.snapshot().released()==3 && h.snapshot().accepted()==3 && h.snapshot().held()==0,
                "rollback must not inflate the successful release count");
        check(d.releases.size()==4 && d.releases.contains(81),"partial acquisition still gets one cleanup");
        h.reset();
        for(int i=1;i<50;i++)h.observe(i);
        check(d.active.isEmpty(),"failure cannot be disabled by a mode switch");
        d=new Driver();h=new ArrivalHolds<>(d);
        for(int i=82;i<=90;i++)h.observe(i);
        for(int i=0;i<ArrivalHolds.HOLD;i++)h.tick();
        check(!h.healthy() && h.snapshot().releaseErrors()==1 && d.errors==1 && d.active.isEmpty(),
                "release error drains remaining tickets");
    }
}

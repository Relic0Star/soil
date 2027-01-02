package dev.regionforge.core;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

final class SavePacerTest {
    private int checks;
    private void check(boolean ok) {
        if (!ok) throw new AssertionError("Autosave pacing check " + checks);
        checks++;
    }

    private static final class World implements SavePacer.Source {
        int length, snapshots, visits, saved;
        boolean broken;
        final Set<Long> dirty = new HashSet<>();
        final AtomicLong clock = new AtomicLong();
        long cost;
        World(int n) { length=n; }
        public int size() { return length; }
        public long[] keys() {
            snapshots++;
            long[] keys=new long[length];
            for (int i=0;i<length;i++) keys[i]=i;
            return keys;
        }
        public boolean write(long key) {
            visits++;
            clock.addAndGet(cost);
            if (broken) throw new IllegalStateException("synthetic store refusal");
            if (key>=length || !dirty.remove(key)) return false;
            saved++;
            return true;
        }
    }

    int run() {
        var w=new World(10_000);
        for (long i=0;i<w.length;i++) w.dirty.add(i);
        var p=new SavePacer(w.clock::get);
        for (int tick=0;tick<6000;tick++) {
            int v=w.visits,s=w.saved;
            p.tick(tick,w);
            check(w.visits-v<=48 && w.saved-s<=3);
            if (tick<400 || tick>=5950) check(w.visits==v);
            if (tick==4200) {
                check(w.dirty.isEmpty() && w.saved==10_000);
                w.dirty.add(4L);
            }
        }
        check(w.snapshots==2 && w.visits==20_000 && w.saved==10_001);
        check(p.scans()==2 && p.checked()==w.visits && p.saved()==w.saved && p.healthy());
        check(p.pending()==0 && p.largest()==3);
        p.tick(6000,w);
        check(w.visits==20_000);
        w.cost=2_000_001;
        p.tick(6400,w);
        check(w.snapshots==3 && w.visits==20_001 && p.pending()==9_999);
        p.tick(6400,w);
        check(w.visits==20_001);
        p.tick(6401,null);
        check(p.pending()==0);
        p.tick(6402,w);
        check(w.snapshots==3);
        w.length=6;
        w.dirty.add(1L);
        p.tick(10800,w);
        check(p.pending()==5);
        w.length=1;
        p.tick(10801,w);
        check(w.dirty.contains(1L));
        p.tick(11950,w);
        check(p.pending()==0);
        w.length=1_000_000;
        p.tick(12400,w);
        check(w.snapshots==4 && p.pending()==0);
        w.length=32;
        w.broken=true;
        boolean failed=false;
        try { p.tick(16800,w); }
        catch (IllegalStateException expected) { failed=true; }
        check(failed && !p.healthy() && p.pending()==0);
        int reads=w.visits;
        w.broken=false;
        p.tick(18400,w);
        check(reads==w.visits);
        var idle=new World(0);
        var cold=new SavePacer(idle.clock::get);
        cold.tick(400,idle);
        check(idle.snapshots==0);
        idle.length=64;
        cold.tick(4800,idle);
        check(idle.visits==48 && idle.saved==0);
        cold.tick(4801,idle);
        check(idle.visits==64 && cold.pending()==0);
        // A destination can appear long after the startup sweep. Leave headroom
        // before tick 6000 instead of queueing an entire new area at the end.
        var moving=new World(1024);
        var travel=new SavePacer(moving.clock::get);
        for(int tick=0;tick<6000;tick++){
            if(tick==1500){
                moving.length=19_000;
                for(long i=0;i<4500;i++)moving.dirty.add(i*4);
            }
            if(tick==4650){
                check(moving.dirty.isEmpty()&&moving.saved==4500);
                for(long i=0;i<300;i++)moving.dirty.add(i*17);
            }
            int before=moving.saved;
            travel.tick(tick,moving);
            check(moving.saved-before<=2);
        }
        check(travel.scans()==3&&travel.pending()==0&&travel.saved()==4800&&moving.dirty.isEmpty());
        check(travel.largest()==2);
        // A large, unfinished first snapshot must not get rewound at the
        // mid-cycle opportunity. The later keys would otherwise starve.
        var slow=new World(12_000);
        slow.cost=2_000_001;
        var longRun=new SavePacer(slow.clock::get);
        for(int tick=399;tick<5950;tick++)longRun.tick(tick,slow);
        check(slow.snapshots==1&&slow.visits==5550&&longRun.pending()==6450);
        longRun.tick(5950,slow);
        check(longRun.pending()==0);
        return checks;
    }
}

package dev.regionforge.core;

import java.util.Random;

final class DispatchTunerTest {
    private int checks, visits;
    private long clock, reads;
    private boolean ranParallel;
    private DispatchTuner fresh() {
        return new DispatchTuner(() -> { reads++; return clock; });
    }
    private void check(boolean valid) {
        if (!valid) throw new AssertionError("Dispatch check "+checks);
        checks++;
    }
    private boolean one(DispatchTuner policy,long tick,int size,int groups,long weight,long max,int villagers,
                        long parallel,long serial) {
        int previous=visits;
        policy.run(tick,size,groups,weight,max,villagers,
                () -> { visits++; ranParallel=true; clock+=parallel; },
                () -> { visits++; ranParallel=false; clock+=serial; });
        check(visits==previous+1);
        return ranParallel;
    }
    private boolean pen(DispatchTuner policy,long tick,long parallel,long serial) {
        return one(policy,tick,96,4,384,96,0,parallel,serial);
    }
    private void trial(DispatchTuner policy,long start,long parallel,long serial) {
        for (int i=0;i<32;i++) {
            boolean expected=(i%4==0 || i%4==3);
            check(pen(policy,start+i,parallel,serial)==expected);
        }
    }
    private void verifySamples(DispatchTuner t,long serial,long parallel,long slow,long fast) {
        var counts=t.stats();
        check(counts.serialSamples()==serial && counts.parallelSamples()==parallel
                && counts.serialChoices()==slow && counts.parallelChoices()==fast);
    }
    int run() {
        var a=fresh();
        trial(a,0,1500,1000);
        verifySamples(a,16,16,1,0);
        long end=reads;
        for (int i=32;i<631;i++) check(!pen(a,i,1,10000));
        check(reads==end && a.stats().serialRuns()==599 && a.stats().parallelRuns()==0);
        trial(a,631,600,1000);
        verifySamples(a,32,32,1,1);
        check(pen(a,663,5000,1));
        check(a.stats().parallelRuns()==1);
        // A tick rollback must not carry an old decision into the new time.
        trial(a,20,100,100);
        verifySamples(a,48,48,2,1);
        check(!pen(a,52,2,1));
        check(pen(a,300,5,4)); // cold after 200 ticks of inactivity
        check(!pen(a,301,5,4));
        a.clear();
        check(pen(a,302,5,4));
        verifySamples(a,49,50,2,1);

        var b=fresh();
        trial(b,0,951,1000);
        check(!pen(b,32,1,2)); // less than 5% even when all pairs win
        var c=fresh();
        trial(c,0,950,1000);
        check(pen(c,32,2,1));
        var ties=fresh();
        for (int i=0;i<32;i++) pen(ties,i,i/2<9?30:101,100);
        check(!pen(ties,32,50,100)); // median alone cannot select parallel
        var spike=fresh();
        for(int i=0;i<32;i++)pen(spike,i,i==0?4_000_000_000L:600,1000);
        check(pen(spike,32,1,2));
        var normalized=fresh();
        for(int i=0;i<32;i++) {
            int size=i%4==0||i%4==3 ? 120 : 72;
            one(normalized,i,size,4,4L*size,size,0,size*800L,size*1000L);
        }
        check(pen(normalized,32,1,2));
        var isolated=fresh();
        trial(isolated,0,200,100);
        check(one(isolated,32,96,2,384,192,0,4,5));
        check(one(isolated,32,96,4,384,288,0,4,5));
        check(one(isolated,32,128,4,512,128,0,4,5));
        check(one(isolated,32,96,4,96,24,0,4,5));
        check(one(isolated,32,96,4,384,96,4,4,5));
        check(one(isolated,32,96,4,384,96,24,4,5));
        check(!pen(isolated,32,4,5));
        verifySamples(isolated,16,22,1,0);

        var bad=fresh();
        for(long delta:new long[]{0,-5,Long.MIN_VALUE,5_000_000_001L})check(pen(bad,1,delta,1));
        verifySamples(bad,0,0,0,0);
        var marker=new IllegalStateException("no replay");
        try {
            bad.run(1,96,4,384,96,0,()->{throw marker;},()->{throw new AssertionError("replayed");});
            throw new AssertionError("swallowed");
        } catch (IllegalStateException e) { check(e==marker); }
        verifySamples(bad,0,0,0,0);
        check(pen(bad,2,2,1));
        try {
            bad.run(3,96,4,384,96,0,()->{throw new AssertionError("replayed");},()->{throw marker;});
            throw new AssertionError("swallowed");
        } catch (IllegalStateException e) { check(e==marker); }
        verifySamples(bad,0,1,0,0);
        clock=Long.MAX_VALUE-2;
        check(!pen(bad,4,1,9)); // nanoTime wraps
        verifySamples(bad,1,1,0,0);
        var rng=new Random(105038L);
        var stress=fresh();
        for(int i=0;i<50000;i++){
            int n=2+rng.nextInt(4000),groups=2+rng.nextInt(Math.min(12,n)-1);
            int villagers=rng.nextInt(n+1);
            long weight=n+3L*(villagers+rng.nextInt(n-villagers+1));
            one(stress,i/2,n,groups,weight,1+(weight-1)/groups,villagers,10+rng.nextInt(8000),10+rng.nextInt(8000));
        }
        var s=stress.stats();
        check(s.parallelSamples()+s.serialSamples()+s.parallelRuns()+s.serialRuns()==50000);
        check(s.serialChoices()+s.parallelChoices()>0);
        System.out.println("PASS 50,000 changing entity batches, paired timing, outliers, stale choices and no replay");
        return checks;
    }
}

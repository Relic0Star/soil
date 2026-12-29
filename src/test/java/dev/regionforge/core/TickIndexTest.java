package dev.regionforge.core;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.*;

final class TickIndexTest {
    private int checks;
    private void check(boolean ok) {
        if (!ok) throw new AssertionError("tick index "+checks);
        checks++;
    }
    int run() throws Exception {
        var index=new TickIndex(Thread.currentThread(),true);
        check(index.ownerEnabled());
        var worker=Executors.newSingleThreadExecutor();
        try {
            check(worker.submit(()->!index.ownerEnabled() && index.open()==null).get(3,TimeUnit.SECONDS));
            var rng=new Random(528736L);
            var active=new boolean[4096];
            TickIndex.Page first=null;
            for (int n=0;n<TickIndex.BUDGET;n++) {
                var page=index.open();
                if (n==0) first=page;
                check(page!=null&&!page.inert(0)&&!page.inert(4095));
                for (int i=0;i<4096;i++) active[i]=(i==n || i==4095-n || rng.nextInt(67)==1);
                check(page.fill(i->active[i]));
                for(int y=0;y<16;y++) for(int z=0;z<16;z++) for(int x=0;x<16;x++) {
                    int id=TickIndex.position(x,y,z);
                    check(id==x+z*16+y*256);
                    check(page.inert(id)!=active[id]);
                }
                check(!page.inert(-1)&&!page.inert(4096));
                check(!page.fill(i->false));
            }
            check(index.open()==null);
            check(TickIndex.position(-1,0,0)<0 && TickIndex.position(0,16,0)<0 && TickIndex.position(0,0,16)<0);
            check(TickIndex.position(17,0,1)<0 && TickIndex.position(0,-1,2)<0 && TickIndex.position(0,0,-6)<0);
            first.detach();
            check(!first.inert(1)&&!first.fill(i->false));
            index.tick();
            var replaced=index.open();
            check(!replaced.fill(i->{if(i==4080)replaced.detach();return false;}));
            check(!replaced.inert(7));
            var bad=index.open();
            try {bad.fill(i->{if(i==341)throw new IllegalStateException("probe");return false;});throw new AssertionError();}
            catch(IllegalStateException expected){check(expected.getMessage().equals("probe"));}
            check(!bad.inert(0)&&!bad.inert(340)&&!bad.fill(i->false));
            // Compare against the independent form used by Level.getBlockRandomPos.
            // Exercise signed overflow, zero, every bit position, active fluids,
            // last-sample hits and early rejection without partial advancement.
            var all=index.open();
            check(all.fill(i->false));
            int[] counts={1,2,3,4,7,16,64,128,256,512};
            for(int start:new int[]{0,1,-1,Integer.MIN_VALUE,Integer.MAX_VALUE,-1013904223}){
                for(int speed:counts){
                    int seed=start;
                    for(int i=0;i<speed;i++){
                        seed=seed*3+1013904223;
                        int value=seed>>2;
                        int x=value&15,z=(value>>8)&15,y=(value>>16)&15;
                        check(TickIndex.sample(seed)==TickIndex.position(x,y,z));
                    }
                    check(all.advance(start,speed)==Integer.toUnsignedLong(seed));
                }
            }
            check(all.advance(0,0)==-1 && all.advance(1,513)==-1 && all.advance(0,-1)==-1);
            int seed=0x5a1b2234;
            for(int i=0;i<75000;i++){
                int origin=seed;
                seed=seed*3+1013904223;
                int value=seed>>2;
                int x=value&15,z=(value>>8)&15,y=(value>>16)&15;
                check(TickIndex.sample(seed)==TickIndex.position(x,y,z));
                check(all.advance(origin,1)==Integer.toUnsignedLong(seed));
            }
            for(int n=0;n<250;n++){
                if(n%8==0)index.tick();
                var checked=index.open();
                Arrays.fill(active,false);
                for(int i=0;i<14;i++)active[rng.nextInt(4096)]=true;
                check(checked.fill(i->active[i]));
                for(int speed:counts){
                    int start=rng.nextInt();
                    seed=start;
                    boolean reject=false;
                    for(int i=0;i<speed;i++){
                        seed=seed*3+1013904223;
                        int value=seed>>2;
                        int pos=(value&15)+16*((value>>8)&15)+256*((value>>16)&15);
                        if(active[pos])reject=true;
                    }
                    check(checked.advance(start,speed)==(reject?-1:Integer.toUnsignedLong(seed)));
                }
                checked.detach();
                check(checked.advance(seed,3)==-1);
            }
            all.detach();
            check(all.advance(0,3)==-1);
            index.tick();
            var edited=index.open();
            check(edited.fill(i->i==512));
            for(int i=0;i<200;i++)check(index.changed(edited,512));
            check(!edited.inert(512)&&edited.inert(513));
            // Every touched cell becomes a conservative native fallback. A
            // repeat write or a remove can never make it a negative answer.
            for(int i=0;i<64;i++){
                int key=(i*65)&4095;
                check(index.changed(edited,key));
                check(index.changed(edited,key));
                check(!edited.inert(key));
            }
            check(!edited.inert(0)&&!edited.inert(4095));
            check(!index.changed(edited,1)&&edited.detached());
            check(edited.advance(42,3)==-1);
            var partial=index.open();
            check(!partial.fill(i->{if(i==315)check(!index.changed(partial,0));return false;}));
            check(partial.detached());
            var foreign=index.open();
            check(foreign.fill(i->false));
            check(!worker.submit(()->index.changed(foreign,42)).get(3,TimeUnit.SECONDS));
            check(foreign.detached()&&!foreign.inert(43));
            var wrong=index.open();
            check(wrong.fill(i->false));
            check(!index.changed(wrong,4096)&&!wrong.inert(0));
            // More than a hundred thousand sampled loops after writes.
            // A hit must agree with a scan of the current authoritative flags.
            for(int iteration=0;iteration<128;iteration++){
                index.tick();
                var page=index.open();
                Arrays.fill(active,false);
                check(page.fill(i->active[i]));
                for(int round=0;round<62;round++){
                    int pos=rng.nextInt(active.length);
                    check(index.changed(page,pos));
                    active[pos]=rng.nextBoolean();
                    check(index.changed(page,pos));
                    check(!page.inert(pos));
                    for(int i=0;i<16;i++){
                        int start=rng.nextInt(),end=start,speed=1+rng.nextInt(24);
                        boolean nativeNeeded=false;
                        for(int j=0;j<speed;j++){
                            end=end*3+1013904223;
                            nativeNeeded|=active[TickIndex.sample(end)];
                        }
                        long result=page.advance(start,speed);
                        check(result<0 || (!nativeNeeded&&result==Integer.toUnsignedLong(end)));
                    }
                }
            }
            check(index.status().contains("indexMarks="));
            index.tick();
            var fresh=index.open();
            check(fresh.fill(i->false)&&fresh.inert(0)&&fresh.inert(4095));
            index.tick();
            for(int i=0;i<TickIndex.CAPACITY;i++){
                if(i%TickIndex.BUDGET==0)index.tick();
                check(index.open()!=null);
            }
            check(!fresh.inert(0));
            index.tick();
            var live=index.open();
            check(live.fill(i->i==7)&&live.inert(8));
            index.setEnabled(false);
            check(!index.ownerEnabled() && index.open()==null && !live.inert(8));
            index.setEnabled(true);
            check(index.open()!=null);
            index.mismatch();
            index.setEnabled(true);
            check(!index.ownerEnabled()&&index.open()==null);
            check(index.status().contains("mismatches=1"));
        } finally {worker.shutdownNow();}
        return checks;
    }
}

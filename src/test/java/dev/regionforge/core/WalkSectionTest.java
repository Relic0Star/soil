package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

final class WalkSectionTest {
    private int checks;
    private void check(boolean condition) {
        if(!condition)throw new AssertionError("walk section check "+checks);
        checks++;
    }
    private static final Object[] TYPES={new Object(),new Object(),new Object(),new Object(),new Object()};
    int run() throws Exception {
        Random random=new Random(0x76cbb3d7L);
        for(int i=0;i<60000;i++){
            int x=random.nextInt(60_000_001)-30_000_000,y=random.nextInt(4608)-2048,z=random.nextInt(60_000_001)-30_000_000;
            boolean inside=(x-1>>4)==(x+1>>4)&&(y-1>>4)==(y+1>>4)&&(z-1>>4)==(z+1>>4);
            check(WalkSection.interior(x,y,z)==inside);
            if(!inside)continue;
            var cells=new Object[24];
            for(int k=0;k<24;k++)cells[k]=TYPES[random.nextInt(TYPES.length-(i%3==0?1:0))];
            int stop=0;
            while(stop<24 && cells[stop]!=TYPES[4])stop++;
            final int[] visited={0};
            boolean neutral=WalkSection.clear(x,y,z,(px,py,pz)->{
                int n=visited[0]++;
                // Original loop visits x then y then z; it skips the center
                // column in each y plane (indices 10, 13 and 16 of 27).
                int slot=n<10?n:n<12?n+1:n<14?n+2:n+3;
                if(px!=((x+slot/9-1)&15)||py!=((y+slot/3%3-1)&15)||pz!=((z+slot%3-1)&15))
                    throw new AssertionError("path order "+n);
                return cells[n];
            },(state,px,py,pz)->{
                int n=visited[0]-1;
                if(state!=cells[n] || Math.abs(px-x)>1 || Math.abs(py-y)>1 || Math.abs(pz-z)>1 || (px==x&&pz==z))
                    throw new AssertionError("wrong cell");
                return state!=TYPES[4];
            });
            check(neutral==(stop==24));
            check(visited[0]==Math.min(24,stop+1));
        }
        for(int i=-32;i<=32;i++)for(int j=-32;j<=32;j++)for(int k=-32;k<=32;k++){
            boolean expected=(i-1>>4)==(i+1>>4)&&(j-1>>4)==(j+1>>4)&&(k-1>>4)==(k+1>>4);
            check(WalkSection.interior(i,j,k)==expected);
        }
        var same=new WalkSection.Witness();
        AtomicInteger tickets=new AtomicInteger();
        ExecutorService pool=Executors.newFixedThreadPool(8);
        try{
            var work=new ArrayList<Future<?>>();
            for(int i=0;i<8;i++)work.add(pool.submit(()->{
                for(int k=0;k<1000;k++)if(same.checkNext()){
                    tickets.incrementAndGet();
                    same.complete(true);
                }
            }));
            for(var task:work)task.get(5,TimeUnit.SECONDS);
        }finally{pool.shutdownNow();}
        check(tickets.get()==128 && same.checked()==128 && same.ready() && !same.checkNext() && same.healthy());
        // The last outstanding check can be the one that fails. Reservation
        // and a successful return on the other workers don't authorize use.
        var tail=new WalkSection.Witness();
        for(int k=0;k<128;k++)check(tail.checkNext());
        for(int k=0;k<127;k++)tail.complete(true);
        check(tail.checked()==127 && tail.healthy() && !tail.ready() && !tail.checkNext());
        tail.complete(false);
        check(tail.checked()==128 && !tail.healthy() && !tail.ready() && !tail.checkNext());
        var bad=new WalkSection.Witness();
        check(bad.checkNext());
        bad.complete(false);
        check(!bad.healthy() && !bad.ready() && bad.checked()==1 && !bad.checkNext());
        System.out.println("PASS 60,000 path neighborhoods, 274,625 section positions and parallel startup checks");
        return checks;
    }
}

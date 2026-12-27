package dev.regionforge.core;

import java.util.*;

/** Match the encounter order of the original PlayerMap visitor. */
final class SpawnGridTest {
    private int checks;
    private void check(boolean value) { checks++; if(!value)throw new AssertionError("spawn candidate mismatch"); }
    private record Player(int id, double x, double z, boolean spectator) {
        boolean matches(int cx, int cz) {
            double dx=cx*16.0+8-x, dz=cz*16.0+8-z;
            return !spectator && dx*dx+dz*dz<16384.0;
        }
    }
    private void compare(List<Player> current, SpawnGrid<Player> grid, int cx, int cz) {
        var it=grid.select(cx,cz);
        long expected=0,matched=0;
        int last=-1,n=0;
        int candidates=it.candidates();
        for(var entry:current)if(entry.matches(cx,cz))expected|=1L<<entry.id;
        while(it.hasNext()){
            var entry=it.next();
            if(entry.id<=last||entry!=current.get(entry.id))throw new AssertionError("unstable encounter order");
            n++;
            if(entry.matches(cx,cz))matched|=1L<<entry.id;
            last=entry.id;
        }
        check(expected==matched && candidates==n);
    }
    int run(){
        var random=new Random(636970141L);
        int[] extremes={-1_875_000,-32,-17,-16,-9,-8,-1,0,1,7,8,15,16,31,1_874_999};
        for(int n:new int[]{1,4,8,16,31,32,40,63,64}) {
            for(int j=0;j<200;j++) {
                int cx=extremes[j%extremes.length],cz=extremes[random.nextInt(extremes.length)];
                var players=new ArrayList<Player>();
                var grid=new SpawnGrid<Player>(n);
                boolean withinPad=true;
                for(int i=0;i<n;i++){
                    double x=cx*16.0+8+random.nextInt(2049)-1024;
                    double z=cz*16.0+8+random.nextInt(2049)-1024;
                    if(i==n-1){
                        x=cx*16.0+8+switch(j%6){case 0->-136.0;case 1->136.0;case 2->128.0;case 3->-128.0;case 4->127.99999999;default->-127.99999999;};
                        z=cz*16.0+8;
                    }
                    double dx=i==n-1?Math.copySign(-8.0,cx*16.0+8-x):random.nextDouble()*16-8;
                    double dz=i==n-1?0:random.nextDouble()*16-8;
                    var player=new Player(i,x+dx,z+dz,random.nextInt(6)==0);
                    players.add(player);
                    grid.add(player,x,z);
                    grid.validity().moved(x,z,player.x,player.z);
                    // Adding 8 across an exponent boundary may round past the pad.
                    withinPad &= Math.abs(player.x-x)<=8 && Math.abs(player.z-z)<=8;
                }
                check(grid.validity().valid()==withinPad);
                compare(players,grid,cx,cz);
                for(int k=0;k<64;k++)compare(players,grid,cx+random.nextInt(129)-64,cz+random.nextInt(129)-64);
                check(grid.select(Integer.MAX_VALUE,0).candidates()==n);
                check(grid.select(0,Integer.MIN_VALUE).candidates()==n);
                grid.validity().moved(0,0,Math.nextUp(8.0),0);
                check(!grid.validity().valid()&&grid.select(cx,cz).candidates()==n);
            }
        }
        var rounded=new SpawnGrid<Integer>(1);
        rounded.add(0,120.00000001,-248);
        rounded.validity().moved(120.00000001,-248,128.00000001,-248);
        check(!rounded.validity().valid() && rounded.select(-1,-16).next()==0);
        var all=new SpawnGrid<Integer>(64);
        for(int i=0;i<64;i++)all.add(i,i==0?Double.NaN:10000.0*i,i==63?Double.POSITIVE_INFINITY:0);
        var selected=all.select(0,0);
        check(selected.candidates()<64&&selected.candidates()>=2&&selected.next()==0);
        all.validity().invalidate();
        for(int j=1;j<64;j++)check(selected.next()==j);
        check(!selected.hasNext());
        try{selected.next();throw new AssertionError("exhausted cursor");}
        catch(NoSuchElementException expected){check(true);}
        var incomplete=new SpawnGrid<Integer>(2);
        incomplete.add(0,0,0);
        try{incomplete.select(0,0);throw new AssertionError("incomplete grid");}
        catch(IllegalStateException expected){check(true);}
        for(int size:new int[]{0,65})try{new SpawnGrid<Object>(size);throw new AssertionError("invalid size");}
        catch(IllegalArgumentException expected){check(true);}
        System.out.println("PASS 117,000 spawn searches, negative cells, spectators, 64-player order and movement invalidation");
        return checks;
    }
}

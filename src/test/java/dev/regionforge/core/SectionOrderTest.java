package dev.regionforge.core;

import java.util.*;

final class SectionOrderTest {
    private int checks;
    private void check(boolean valid) {
        if (!valid) throw new AssertionError("section order " + checks);
        checks++;
    }
    private static long key(int x,int y,int z) {
        return ((long)x << 42) | (((long)z & 0x3fffffL) << 20) | ((long)y & 0xfffffL);
    }
    int run(){
        var r=new SplittableRandom(27199);
        int shortQueries=0, crossing=0;
        for(int i=0;i<120_000;i++) {
            int x0=r.nextInt(-300,301), y0=r.nextInt(-6,7), z0=r.nextInt(-7,8);
            int x1=x0+r.nextInt(4),y1=y0+r.nextInt(4),z1=z0+r.nextInt(4);
            int n=(x1-x0+1)*(y1-y0+1)*(z1-z0+1);
            boolean use=SectionOrder.small(x0,y0,z0,x1,y1,z1);
            check(use==(n<=24));
            if(!use)continue;
            shortQueries++;
            if(y0<0&&y1>=0 || z0<0&&z1>=0)crossing++;
            var sorted=new TreeSet<Long>();
            for(int x=x0;x<=x1;x++)for(int y=y0;y<=y1;y++)for(int z=z0;z<=z1;z++)
                if(r.nextInt(5)>0)sorted.add(key(x,y,z));
            var direct=new ArrayList<Long>();
            for(int x=x0;x<=x1;x++)for(int k=0;k<=z1-z0;k++)for(int j=0;j<=y1-y0;j++){
                int z=SectionOrder.coordinate(z0,z1,k),y=SectionOrder.coordinate(y0,y1,j);
                long candidate=key(x,y,z);
                if(sorted.contains(candidate))direct.add(candidate);
            }
            check(direct.equals(new ArrayList<>(sorted)));
        }
        check(shortQueries>80000&&crossing>12000);
        check(SectionOrder.small(-1_875_001,-32_768,-1_875_001,-1_875_001,-32_768,-1_875_001));
        check(!SectionOrder.small(0,0,0,1,2,4));
        check(!SectionOrder.small(Integer.MIN_VALUE,0,0,Integer.MAX_VALUE,0,0));
        check(!SectionOrder.small(0,0,0,-1,0,0));
        check(!SectionOrder.small(0,0,0,0,0,Integer.MAX_VALUE));
        check(!SectionOrder.small(0,-100000,0,0,-100000,0));
        return checks;
    }
}

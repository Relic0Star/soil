package dev.regionforge.core;

import java.util.Random;

final class DryVolumeTest {
    int count;
    private void check(boolean ok) {
        if (!ok) throw new AssertionError("unsafe dry-section range");
        count++;
    }
    int run() {
        check(DryVolume.small(-16,-14,0,2,-1,0));
        check(DryVolume.small(15,16,-65,-61,5,6));
        check(!DryVolume.small(-1,1,0,2,3,4));
        check(!DryVolume.small(-2,0,0,2,15,17));
        check(!DryVolume.small(6,6,0,2,3,4));
        check(!DryVolume.small(6,7,0,5,3,4));
        check(!DryVolume.small(Integer.MIN_VALUE,Integer.MAX_VALUE,0,1,2,3));
        check(!DryVolume.small(5,6,Integer.MIN_VALUE,Integer.MAX_VALUE,2,3));
        check(!DryVolume.small(5,6,0,1,Integer.MAX_VALUE,Integer.MIN_VALUE));
        var r=new Random(184229);
        int valid=0;
        for(int i=0;i<100_000;i++){
            int a=r.nextInt(59_999_980)-29_999_990,b=a+r.nextInt(6)-1;
            int c=r.nextInt(402)-70,d=c+r.nextInt(8)-1;
            int e=r.nextInt(59_999_980)-29_999_990,f=e+r.nextInt(6)-1;
            boolean eligible=b>a&&b-a<=3&&d>c&&d-c<=4&&f>e&&f-e<=3;
            if(eligible)for(int x=a;x<b;x++)for(int z=e;z<f;z++)
                eligible&=Math.floorDiv(a,16)==Math.floorDiv(x,16)&&Math.floorDiv(e,16)==Math.floorDiv(z,16);
            check(DryVolume.small(a,b,c,d,e,f)==eligible);
            if(!eligible)continue;
            valid++;
            for(int y=c;y<d;y++)check((y>>4)==(c>>4)||(y>>4)==((d-1)>>4));
        }
        check(valid>8000);
        System.out.println("PASS 100,000 fluid volumes, exclusive bounds, negative chunks and vertical section edges");
        return count;
    }
}

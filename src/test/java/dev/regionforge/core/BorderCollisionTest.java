package dev.regionforge.core;

import java.util.Properties;
import java.util.Random;

/** Match the chunk footprint of the stock padded cursor including corner cases. */
final class BorderCollisionTest {
    private int checks;
    private void check(boolean accepted) {
        if (!accepted) throw new AssertionError("Collision border footprint at "+checks);
        checks++;
    }

    int run() {
        var props = new Properties();
        check(Settings.parse(props,8).borderSearch() && !Settings.disabled().borderSearch());
        props.setProperty("chunk-border-search","false");
        var narrowed = Settings.parse(props,8);
        check(!narrowed.borderSearch() && narrowed.movementScan() && narrowed.supportLookup());
        var exact = SupportBox.of(15.7,98,15.7,16.3,98.000001,16.3,true);
        check(exact!=null && exact.border() && exact.lowX()==0 && exact.highX()==1 && exact.lowZ()==0 && exact.highZ()==1);
        check(SupportBox.of(15.7,98,15.7,16.3,98.000001,16.3,false)==null);
        check(SupportBox.of(-.4,0,-.4,.4,.000001,.4,true).border());
        check(SupportBox.movement(-17,80,31,-15,81,33,true)==null);
        check(SupportBox.movement(-1.0,-64,31,.1,-60,31.1,true)!=null);
        check(SupportBox.of(-.4,0,-.4,.4,2.0,.4,true)==null);
        check(SupportBox.movement(Double.NaN,0,0,1.0,1,1,true)==null);
        check(SupportBox.movement(29_999_999.5,0,0,30_000_000.5,1.0,1.0,true)==null);
        var rng = new Random(0xF04D35A1L);
        int[] counts=new int[5];
        double[] edge={0.0,1.0e-7,-1.0e-7,-1.01e-7,1.01e-7,-.001,.001,-.5,.5};
        for(int i=0;i<80_000;i++) {
            int x=rng.nextInt(-900_000,900_000)*16, z=rng.nextInt(-900_000,900_000)*16;
            double a=x+rng.nextInt(-3,5)+edge[rng.nextInt(edge.length)];
            double c=z+rng.nextInt(-3,5)+edge[rng.nextInt(edge.length)];
            double w=rng.nextInt(26)/10.0, d=rng.nextInt(26)/10.0;
            double y=rng.nextInt(-60,315),height=i%2==0?1e-6:2.75;
            int x0=(int)Math.floor(a-1e-7)-1, x1=(int)Math.floor(a+w+1e-7)+1;
            int z0=(int)Math.floor(c-1e-7)-1, z1=(int)Math.floor(c+d+1e-7)+1;
            var result=i%2==0?SupportBox.of(a,y,c,a+w,y+height,c+d,true)
                    :SupportBox.movement(a,y,c,a+w,y+height,c+d,true);
            check((result!=null)==(x1-x0<=4 && z1-z0<=4));
            if(result==null)continue;
            int minX=Math.floorDiv(x0,16),maxX=Math.floorDiv(x1,16);
            int minZ=Math.floorDiv(z0,16),maxZ=Math.floorDiv(z1,16);
            check(result.lowX()==minX && result.highX()==maxX && result.lowZ()==minZ && result.highZ()==maxZ);
            check(result.border()==(minX!=maxX || minZ!=maxZ));
            boolean inside=Math.floorDiv(x0+1,16)!=Math.floorDiv(x1-1,16)
                    || Math.floorDiv(z0+1,16)!=Math.floorDiv(z1-1,16);
            check(result.crossesInterior()==inside);
            check(result.border() || !result.crossesInterior());
            var old=i%2==0?SupportBox.of(a,y,c,a+w,y+height,c+d)
                    :SupportBox.movement(a,y,c,a+w,y+height,c+d);
            check((old==null)==result.border());
            int mask=0;
            for(int bz=z0;bz<=z1;bz++)for(int bx=x0;bx<=x1;bx++){
                int slot=Math.floorDiv(bx,16)-minX+2*(Math.floorDiv(bz,16)-minZ);
                check(slot>=0 && slot<=3 && result.slot(bx,bz)==slot);
                mask|=1<<slot;
            }
            int n=Integer.bitCount(mask);
            check(n==(maxX-minX+1)*(maxZ-minZ+1));
            counts[n]++;
        }
        check(counts[1]>10_000 && counts[2]>10_000 && counts[4]>5_000);
        System.out.println("PASS 80,000 collision borders, signed seams, corners, padded exterior and disabled fallback");
        return checks;
    }
}

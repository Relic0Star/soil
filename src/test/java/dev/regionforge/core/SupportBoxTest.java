package dev.regionforge.core;

import java.util.Random;

final class SupportBoxTest {
    private int assertions;
    private void check(boolean ok) {
        if (!ok) throw new AssertionError("incorrect support scan bounds");
        assertions++;
    }

    private void movement() {
        check(SupportBox.movement(-8.9, 90, -7.1, -8.1, 91.6, -6.3)!=null);
        check(SupportBox.movement(-1.2, 90, -7.1, -0.5, 91.6, -6.3)==null);
        check(SupportBox.movement(-8, 90, -7, -7, 94.5, -6)==null);
        check(SupportBox.movement(-8, 90, -7, -7, 89, -6)==null);
        check(SupportBox.movement(-8, 90, -7, -7, 91, Double.NaN)==null);
        check(SupportBox.movement(1.0, -64, 3, 1.7, -62, 4)==null);
        check(SupportBox.movement(1.0000002, -64, 3, 1.7, -62, 4)!=null);
        var rng=new Random(0x7719B);
        for(int i=0;i<50_000;i++){
            double x=rng.nextInt(100_000)-50_000+rng.nextInt(4)*.25;
            double y=rng.nextInt(341)-64+rng.nextInt(4)*.25;
            double z=rng.nextInt(100_000)-50_000+rng.nextInt(4)*.25;
            double u=x+rng.nextInt(24)*.125,v=y+rng.nextInt(34)*.125,w=z+rng.nextInt(24)*.125;
            var box=SupportBox.movement(x,y,z,u,v,w);
            int a=(int)Math.floor(x-1e-7)-1,b=(int)Math.floor(y-1e-7)-1,c=(int)Math.floor(z-1e-7)-1;
            int endX=(int)Math.floor(u+1e-7)+1,endY=(int)Math.floor(v+1e-7)+1,endZ=(int)Math.floor(w+1e-7)+1;
            // Exact integer endpoints add one cell on each side before exterior padding.
            boolean fits=endX-a<=4&&endY-b<=7&&endZ-c<=4&&v-y<=4.0
                    &&Math.floorDiv(a,16)==Math.floorDiv(endX,16)&&Math.floorDiv(c,16)==Math.floorDiv(endZ,16);
            check((box!=null)==fits);
            if(box==null)continue;
            // Cursor3D uses x as the least significant coordinate, then y,
            // then z. Exterior full cubes cannot contribute intersections.
            int width=endX-a+1,height=endY-b+1;
            int previous=-1;
            for(int pz=box.z0();pz<=box.z1();pz++)for(int py=box.y0();py<=box.y1();py++)for(int px=box.x0();px<=box.x1();px++){
                int index=px-a+width*(py-b+height*(pz-c));
                check(index>previous);previous=index;
                check(px>a&&px<endX&&py>b&&py<endY&&pz>c&&pz<endZ);
            }
            check(box.x0()==a+1&&box.y0()==b+1&&box.z0()==c+1);
            check(box.x1()==endX-1&&box.y1()==endY-1&&box.z1()==endZ-1);
        }
        System.out.println("PASS 50,000 swept boxes, cursor order, padding, vertical travel, negative coordinates");
    }

    int run() {
        movement();
        check(SupportBox.of(-8.2, -64.0000001, -7.4, -7.8, -64, -6.6) != null);
        check(SupportBox.of(-1, 64, -4, -0.5, 64, -3) == null);
        check(SupportBox.of(6, 64, 7, 10, 64, 8) == null);
        check(SupportBox.of(7, 64, 7, 8, 64.4, 8) == null);
        check(SupportBox.of(7, 64, 7, 6, 64, 8) == null);
        check(SupportBox.of(7, 64, 7, 8, 63, 8) == null);
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 3.0e9}) {
            check(SupportBox.of(bad, 64, 8, bad, 64, 9) == null);
            check(SupportBox.of(8, bad, 8, 9, bad, 9) == null);
            check(SupportBox.of(8, 64, bad, 9, 64, bad) == null);
        }
        var random = new Random(0xA054B);
        double[] offset = {0, -1e-7, 1e-7, 0.00000005, 0.125, 0.499, 0.5, 0.99};
        for (int i=0;i<100_000;i++) {
            double x = random.nextInt(59_999_990)-29_999_995 + offset[random.nextInt(offset.length)];
            double z = random.nextInt(59_999_990)-29_999_995 + offset[random.nextInt(offset.length)];
            double y = random.nextInt(384)-64 + offset[random.nextInt(offset.length)];
            double w = random.nextInt(25)/10.0, h = random.nextInt(9)/10.0;
            double x1=x+w, y1=y+1e-6, z1=z+h;
            var box = SupportBox.of(x,y,z,x1,y1,z1);
            int a = (int)Math.floor(x-1e-7), b = (int)Math.floor(x1+1e-7);
            int c = (int)Math.floor(z-1e-7), d = (int)Math.floor(z1+1e-7);
            boolean eligible = Math.floorDiv(a-1,16)==Math.floorDiv(b+1,16)
                    && Math.floorDiv(c-1,16)==Math.floorDiv(d+1,16) && b-a<=2 && d-c<=2;
            check((box!=null)==eligible);
            if (box!=null) {
                check(box.x0()==a && box.x1()==b && box.z0()==c && box.z1()==d
                        && box.y0()==Math.floor(y-1e-7) && box.y1()==Math.floor(y1+1e-7));
                // No adjacent voxel intersecting the real box can be omitted.
                for (int px=(int)Math.floor(x)-1;px<=Math.floor(x1)+1;px++)
                    if (px<x1&&px+1>x) check(px>=box.x0()&&px<=box.x1());
            }
        }
        System.out.println("PASS 100,000 supporting-block footprints, negative edges, padding and non-finite boxes");
        return assertions;
    }
}

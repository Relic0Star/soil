package dev.regionforge.core;

import java.util.*;

final class LandingOrderTest {
    private int checks;
    private void check(boolean test) {
        if(!test) throw new AssertionError("destination order "+checks);
        checks++;
    }
    private static boolean visible(int x,int z,int radius) {
        int a=Math.max(0,Math.abs(x)-1),b=Math.max(0,Math.abs(z)-1);
        int hi=Math.max(0,Math.max(a,b)-1),lo=Math.min(a,b);
        return hi*hi+lo*lo<radius*radius;
    }
    int run(){
        var random=new Random(87714);
        for(int v=2;v<=34;v++){
            final int radius=v;
            var order=new LandingOrder(v,(x,z)->visible(x,z,radius));
            check(order.view()==v);
            check(order.visits().get(0).equals(new LandingOrder.Offset(0,0)));
            var seen=new HashSet<LandingOrder.Offset>();
            int ring=-1,dist=-1;
            for(var offset:order.visits()){
                check(visible(offset.x(),offset.z(),v));
                check(seen.add(offset));
                check(offset.ring()>ring || offset.ring()==ring && offset.distance()>=dist);
                ring=offset.ring();dist=offset.distance();
            }
            for(int x=-v-1;x<=v+1;x++)for(int z=-v-1;z<=v+1;z++)
                check(seen.contains(new LandingOrder.Offset(x,z))==visible(x,z,v));
            for(int i=0;i<40;i++){
                int cx=random.nextInt(3750001)-1875000,cz=random.nextInt(3750001)-1875000;
                var rel=order.visits().get(random.nextInt(order.visits().size()));
                check(visible((cx+rel.x())-cx,(cz+rel.z())-cz,v));
            }
            var sparse=new LandingOrder(v,(x,z)->x==0&&z==0 || x==radius&&z==1);
            check(sparse.visits().equals(List.of(new LandingOrder.Offset(0,0),new LandingOrder.Offset(v,1))));
        }
        for(int invalid:new int[]{Integer.MIN_VALUE,-1,0,1,35,Integer.MAX_VALUE}) {
            try { new LandingOrder(invalid,(x,z)->true); throw new AssertionError("accepted radius"); }
            catch(IllegalArgumentException ok){checks++;}
        }
        return checks;
    }
}

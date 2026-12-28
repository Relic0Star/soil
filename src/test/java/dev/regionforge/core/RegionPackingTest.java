package dev.regionforge.core;

import java.util.*;

/** Compatibility oracle for the previous union-by-size topology. Group
 * representatives also determine random seeds, so compare them exactly. */
final class RegionPackingTest {
    private int checks;
    private void check(boolean ok) {
        if(!ok)throw new AssertionError("Regional plan mismatch at "+checks);
        checks++;
    }
    private record Input(int chunkX,int chunkZ,int weight,int id) {}
    private record Key(int x,int z) {}
    private static final class Part {
        final Key lead;
        final Set<Key> cells=new HashSet<>();
        final List<Integer> items=new ArrayList<>();
        long weight;
        Part(Key key){lead=key;cells.add(key);}
    }

    // Deliberately uses explicit sets and relabels every cell of each
    // smaller component instead of path compression or an open table.
    private static List<RegionPlan.Group<Integer>> reference(int width,List<Input> raw){
        Map<Key,Part> parts=new HashMap<>();
        List<Key> keys=new ArrayList<>();
        for(var item:raw){
            var k=new Key(Math.floorDiv(item.chunkX,width),Math.floorDiv(item.chunkZ,width));
            keys.add(k);
            if(parts.containsKey(k))continue;
            var a=new Part(k);
            parts.put(k,a);
            for(int dx=-1;dx<=1;dx++)for(int dz=-1;dz<=1;dz++){
                long x=k.x+(long)dx,z=k.z+(long)dz;
                if((int)x!=x || (int)z!=z)continue;
                var b=parts.get(new Key((int)x,(int)z));
                if(b==null || a==b)continue;
                if(a.cells.size()<b.cells.size()){
                    var previous=a;a=b;b=previous;
                }
                for(var cell:b.cells){parts.put(cell,a);a.cells.add(cell);}
            }
        }
        var order=new LinkedHashSet<Part>();
        for(int i=0;i<raw.size();i++){
            var p=parts.get(keys.get(i));
            order.add(p);
            p.items.add(raw.get(i).id);
            p.weight+=raw.get(i).weight;
        }
        return order.stream().sorted(Comparator.comparingLong((Part p)->p.weight).reversed())
            .map(p->new RegionPlan.Group<>(p.lead.x,p.lead.z,List.copyOf(p.items),p.weight)).toList();
    }
    private void compare(int width,List<Input> input) {
        var expected=reference(width,input);
        var plan=new RegionPlan<Integer>(width);
        for(var p:input)plan.add(p.chunkX,p.chunkZ,p.weight,p.id);
        var result=plan.seal();
        check(result.equals(expected));
        check(result.stream().mapToLong(RegionPlan.Group::weight).sum()==input.stream().mapToLong(Input::weight).sum());
        check(result.stream().mapToInt(g->g.items().size()).sum()==input.size());
        try {result.clear();throw new AssertionError("mutable group list");}
        catch(UnsupportedOperationException good){checks++;}
        if(!result.isEmpty()){
            try {result.get(0).items().set(0,-1);throw new AssertionError("mutable payload list");}
            catch(UnsupportedOperationException good){checks++;}
        }
        try {plan.add(1,2,1,0);throw new AssertionError("sealed plan reopened");}
        catch(IllegalStateException good){checks++;}
        try {plan.seal();throw new AssertionError("double seal");}
        catch(IllegalStateException good){checks++;}
    }

    int run(){
        var rng=new Random(0xC04A1C48L);
        compare(1,List.of());
        var points=new ArrayList<Input>();
        for(int x:new int[]{Integer.MIN_VALUE,Integer.MIN_VALUE+1,-2,-1,0,1,2,Integer.MAX_VALUE-1,Integer.MAX_VALUE})
            for(int z:new int[]{Integer.MIN_VALUE,-1,0,1,Integer.MAX_VALUE})
                points.add(new Input(x,z,Integer.MAX_VALUE,points.size()));
        compare(1,points);
        compare(1024,points);
        for(int round=0;round<600;round++){
            int n=1+rng.nextInt(340),width=1+rng.nextInt(64);
            points.clear();
            for(int i=0;i<n;i++){
                int x=rng.nextInt(-600,601),z=rng.nextInt(-600,601);
                if(round%5==0)z=x;
                if(round%5==1){x=(i%7)*32*width;z=0;}
                if(round%5==2&&i%3!=0){x=width-1;z=-width;}
                int weight=round%4==0?1:(i%17==0?Integer.MAX_VALUE:rng.nextInt(1,92));
                points.add(new Input(x,z,weight,i));
            }
            compare(width,points);
        }
        points.clear();
        for(int i=0;i<8192;i++)points.add(new Input(i*2,i*2,1,i));
        compare(1,points);
        for(int i=0;i<8191;i++)points.add(new Input(i*2+1,i*2+1,2,i+8192));
        compare(1,points);
        System.out.println("PASS 605 weighted topologies, stable seeds, late bridges, immutable order and signed extremes");
        return checks;
    }
}

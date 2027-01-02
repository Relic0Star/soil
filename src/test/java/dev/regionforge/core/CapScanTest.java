package dev.regionforge.core;

import java.util.*;
import java.util.function.BiFunction;

/** Independent iterator oracle. The count for one player can change between
 * two category checks on the very same list of nearby players. */
final class CapScanTest {
    private int checks;
    private void check(boolean value) { if(!value)throw new AssertionError("local cap result or visit order"); checks++; }
    private record Counts(int[] values) {
        boolean permits(int category) { return values[category]<category+1; }
    }
    private static final BiFunction<Counts,Integer,Boolean> RULE = Counts::permits;

    private static boolean oracle(List<Integer> players,Map<Integer,Counts> counts,int category,List<Integer> visits){
        for(int player:players){
            visits.add(player);
            var record=counts.get(player);
            if(record==null || record.permits(category))return true;
        }
        return false;
    }

    int run(){
        var visits=new ArrayList<Integer>();
        var counts=new HashMap<Integer,Counts>(){
            @Override public Counts get(Object player) {visits.add((Integer)player);return super.get(player);}
        };
        var expected=new ArrayList<Integer>();
        var rng=new Random(0x5ca149L);
        for(int round=0;round<4096;round++){
            var editable=new ArrayList<Integer>();
            int size=round%65;
            counts.clear();
            for(int i=0;i<size;i++){
                editable.add(i);
                if(i==size-1 && round%3==0)continue;
                var values=new int[6];
                for(int j=0;j<6;j++)values[j]=round%4==0?j+1:rng.nextInt(12);
                counts.put(i,new Counts(values));
            }
            Collections.shuffle(editable,rng);
            var list=List.copyOf(editable);
            for(int category=0;category<6;category++){
                visits.clear();
                expected.clear();
                boolean result=oracle(list,new HashMap<>(counts),category,expected);
                check(Objects.equals(CapScan.test(list,counts,category,RULE),result));
                check(visits.equals(expected));
                for(var value:counts.values())value.values[category]++;
                expected.clear();
                visits.clear();
                result=oracle(list,new HashMap<>(counts),category,expected);
                check(Objects.equals(CapScan.test(list,counts,category,RULE),result));
                check(visits.equals(expected));
            }
        }
        counts.clear();
        var one=new Counts(new int[6]);
        var players=List.of(2,7);
        check(Boolean.TRUE.equals(CapScan.test(players,counts,0,RULE)));
        counts.put(2,one);
        counts.put(7,one);
        check(Boolean.TRUE.equals(CapScan.test(players,counts,0,RULE)));
        one.values[0]++;
        check(Boolean.FALSE.equals(CapScan.test(players,counts,0,RULE)));
        check(Boolean.TRUE.equals(CapScan.test(players,counts,1,RULE)));
        check(CapScan.test(players,counts,0,(c,k)->null)==null);
        counts.remove(2);
        check(Boolean.TRUE.equals(CapScan.test(players,counts,0,(c,k)->{throw new AssertionError("late evaluation");})));
        var withoutIterator=new AbstractList<Integer>(){
            @Override public int size(){return players.size();}
            @Override public Integer get(int n){return players.get(n);}
            @Override public Iterator<Integer> iterator(){throw new AssertionError("created iterator");}
        };
        check(Boolean.TRUE.equals(CapScan.test(withoutIterator,counts,0,RULE)));
        System.out.println("PASS local caps, 49152 live decisions, membership, category changes and visit order");
        return checks;
    }
}

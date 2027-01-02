package dev.regionforge.core;

import java.util.*;

/** The result of Forge's event is authoritative, including ordering and
 * multiplicity. Even a value-equal replacement belongs to the listener. */
final class SpawnTableTest {
    private int checks;
    private void expect(boolean ok) {
        if(!ok)throw new AssertionError("spawn table entry identity or order");
        checks++;
    }
    private static class Entry {
        final int weight;
        Entry(int weight) {this.weight=weight;}
        @Override public int hashCode(){return weight;}
        @Override public boolean equals(Object o){return o instanceof Entry e && e.weight==weight;}
    }
    private static final class Custom extends Entry {
        Custom(int weight){super(weight);}
    }
    private void compare(List<Entry> original,List<Entry> updated){
        var left=original.iterator();
        var right=updated.iterator();
        boolean match=true;
        while(left.hasNext() && right.hasNext()){
            Entry a=left.next(),b=right.next();
            if(a!=b || a==null || a.getClass()!=Entry.class)match=false;
        }
        if(left.hasNext() || right.hasNext())match=false;
        boolean identical=SpawnTables.unchanged(original,Collections.unmodifiableList(updated),Entry.class);
        expect(match==identical);
        if(identical){
            long old=original.stream().mapToLong(x->x.weight).sum();
            long current=updated.stream().mapToLong(x->x.weight).sum();
            if(old!=current)throw new AssertionError("weight changed");
        }
    }
    int run(){
        var a=new Entry(1);
        var b=new Entry(1);
        var c=new Custom(1);
        compare(List.of(),List.of());
        compare(List.of(a),List.of(a));
        compare(List.of(a),List.of(b));
        compare(List.of(c),List.of(c));
        compare(List.of(a,b,a),List.of(a,a,b));
        compare(List.of(a,b),List.of(a,b,a));
        compare(List.of(a,b),List.of(a));
        compare(Arrays.asList(a,null),Arrays.asList(a,null));
        var random=new Random(0x570550L);
        for(int i=0;i<16384;i++){
            var list=new ArrayList<Entry>();
            int size=1+random.nextInt(64);
            for(int j=0;j<size;j++)
                list.add(random.nextInt(5)==0?a:new Entry(1+random.nextInt(250)));
            int index=random.nextInt(size);
            if(i%10==0)list.set(index,c);
            var before=List.copyOf(list);
            switch(i%8){
                case 0 -> list.remove(index);
                case 1 -> list.add(index,a);
                case 2 -> list.set(index,new Entry(list.get(index).weight));
                case 3 -> Collections.swap(list,index,random.nextInt(size));
                case 4 -> Collections.reverse(list);
                case 5 -> list.clear();
                case 6 -> list.set(index,c);
                default -> {}
            }
            compare(before,list);
        }
        System.out.println("PASS 16392 event list checks, identity, order, duplicates, edits and subclasses");
        return checks;
    }
}

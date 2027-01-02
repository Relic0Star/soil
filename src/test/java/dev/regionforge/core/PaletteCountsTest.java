package dev.regionforge.core;

import java.util.*;

/** Compare both cardinalities and first-insertion order. The latter controls
 * the layout and iteration order of the original primitive hash table. */
final class PaletteCountsTest {
    private int checks;
    private void check(boolean ok) {
        if (!ok) throw new AssertionError("palette histogram or order changed");
        checks++;
    }

    private void verify(int[] ids) {
        var counter = new PaletteCounts();
        var reference = new LinkedHashMap<Integer,Integer>();
        boolean old = false;
        var replay = new LinkedHashMap<Integer,Integer>();
        for (int id : ids) {
            int n = reference.getOrDefault(id,0);
            reference.put(id,n+1);
            if (!old && !PaletteCounts.local(id)) {
                for (int j=0; j<counter.size(); j++) {
                    int key = counter.key(j);
                    replay.put(key,counter.count(key));
                }
                old = true;
            }
            if (old) replay.merge(id,1,Integer::sum);
            else if (counter.increment(id)!=n) throw new AssertionError("wrong previous count");
        }
        if (!old) {
            for (int j=0; j<counter.size(); j++) {
                int key=counter.key(j);
                replay.put(key,counter.count(key));
            }
        }
        check(replay.equals(reference));
        check(List.copyOf(replay.keySet()).equals(List.copyOf(reference.keySet())));
        check(replay.values().stream().mapToInt(Integer::intValue).sum()==ids.length);
    }

    int run() {
        check(!PaletteCounts.local(-1) && !PaletteCounts.local(Integer.MIN_VALUE));
        check(PaletteCounts.local(0) && PaletteCounts.local(63) && !PaletteCounts.local(64));
        check(!PaletteCounts.local(Integer.MAX_VALUE));
        verify(new int[0]);
        verify(new int[4096]);
        verify(new int[]{63,15,0,64,63,0,-1,15,Integer.MIN_VALUE,Integer.MAX_VALUE});
        var random = new SplittableRandom(3817459);
        int[] data=new int[4096];
        for (int round=0; round<1024; round++) {
            int bound=1+random.nextInt(64);
            for(int i=0;i<data.length;i++) data[i]=random.nextInt(bound);
            if(round%4==1)data[0]=64;
            if(round%4==2)data[4095]=255;
            if(round%4==3)data[random.nextInt(4096)]=random.nextInt(256,1<<18);
            verify(data);
        }
        for(int round=0;round<8192;round++) {
            int[] shortRun=new int[round%193];
            int bound=1+random.nextInt(63);
            for(int i=0;i<shortRun.length;i++)shortRun[i]=random.nextInt(bound);
            verify(shortRun);
        }
        System.out.println("PASS 9,219 section histograms, first occurrence order and exact fallback");
        return checks;
    }
}

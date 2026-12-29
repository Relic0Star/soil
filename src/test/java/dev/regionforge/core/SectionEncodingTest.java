package dev.regionforge.core;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

final class SectionEncodingTest {
    private int checks;
    private void check(boolean condition) {
        if (!condition) throw new AssertionError("section encoding "+checks);
        checks++;
    }
    int run() {
        var random=new Random(159760681L);
        for(int pass=0;pass<256;pass++){
            int width=pass+1;
            int[] ids=new int[4096];
            for(int i=0;i<ids.length;i++) ids[i]=random.nextInt(width);
            ids[0]=width-1;
            ids[4095]=0;
            int[] expected=ids.clone();
            var order=new LinkedHashMap<Integer,Integer>();
            for(int i=0;i<ids.length;i++){
                // Two source ids can name the same registry state.
                int state=ids[i]%173;
                order.putIfAbsent(state,order.size());
                expected[i]=order.get(state);
            }
            var actual=new LinkedHashMap<Integer,Integer>();
            var visited=new BitSet();
            check(SectionEncoding.remap(ids,id->{
                check(!visited.get(id));
                visited.set(id);
                int state=id%173;
                actual.putIfAbsent(state,actual.size());
                return actual.get(state);
            }));
            check(Arrays.equals(ids,expected));
            check(actual.equals(order));
        }
        for(int size:new int[]{0,64,4095,4096,4097})for(int pos:new int[]{0,32,4095})
            for(int value:new int[]{-1,256,99999,Integer.MIN_VALUE,Integer.MAX_VALUE}){
                int[] ids=new int[size];
                if(pos<size)ids[pos]=value;
                var before=ids.clone();
                check(!SectionEncoding.remap(ids,id->{throw new AssertionError("fallback called mapper");}));
                check(Arrays.equals(ids,before));
            }
        var calls=new AtomicInteger();
        int[] partial=new int[4096];
        Arrays.fill(partial,19);
        partial[2048]=11;
        try{
            SectionEncoding.remap(partial,id->{
                calls.incrementAndGet();
                if(id==11)throw new IllegalStateException("probe");
                return 7;
            });
            throw new AssertionError("mapping exception suppressed");
        }catch(IllegalStateException ex){check(ex.getMessage().equals("probe")&&calls.get()==2);}
        for(int pass=0;pass<144;pass++){
            int[] ids=new int[4096];
            for(int i=0;i<ids.length;i++) ids[i]=pass<16?pass:pass<32?i&15:random.nextInt();
            var original=ids.clone();
            long[] packed=SectionEncoding.pack4(ids);
            check(packed.length==256&&Arrays.equals(ids,original));
            for(int i=0;i<ids.length;i++) check(((packed[i/16]>>>((i%16)*4))&15)==(ids[i]&15));
            packed[0]^=1;
            check(SectionEncoding.pack4(ids)[0]!=packed[0]);
        }
        check(SectionEncoding.pack4(new int[4095])==null&&SectionEncoding.pack4(new int[4097])==null);
        return checks;
    }
}

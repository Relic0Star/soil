package dev.regionforge.core;

import java.util.*;

final class TickHealthTest {
    private int checks;
    private void ok(boolean condition) {
        if (!condition) throw new AssertionError("incorrect tick health sample");
        checks++;
    }
    private static final long MS=1_000_000L;
    int run() {
        var h = new TickHealth();
        ok(h.window(100).describe().contains("samples=0"));
        h.end(50);
        long t = Long.MAX_VALUE-200*MS;
        h.start(t);
        for (int i=0;i<1200;i++) {
            h.end(t + (i%20==0?51:40)*MS);
            t += 60*MS;
            h.start(t);
        }
        var w=h.window(1200);
        ok(w.gaps()==0 && w.samples()==1200 && Math.abs(w.tps()-1000.0/60)<1e-9);
        ok(w.intervalMs()==60 && w.workP95()==40 && w.workMax()==51 && w.over53()==60 && w.over100()==0);
        ok(w.describe().contains("tps=16.67") && w.describe().contains("workP95=40.00"));
        for (int i=0;i<100;i++) {
            h.end(t+50*MS);
            t += (i==0?150:i==1?100:50)*MS;
            h.start(t);
        }
        w=h.window(100);
        ok(w.samples()==100 && w.workMs()==50 && w.over53()==0 && w.over100()==1);
        ok(w.intervalMax()==150 && w.intervalP95()==50 && w.intervalMs()==51.5);
        ok(h.window(1200).over53()==55 && h.window(1200).over100()==1);
        h.start(t+MS);
        ok(h.window(100).samples()==0 && h.window(100).gaps()==1);
        h.end(t+9*MS); h.end(t+10*MS); h.start(t+11*MS);
        ok(h.window(100).samples()==0 && h.window(100).gaps()==2);
        h.end(t+20*MS); h.start(t+19*MS);
        ok(h.window(100).samples()==0 && h.window(100).gaps()==3);
        h.end(t+20*MS); h.start(t+31*MS);
        ok(h.window(100).tps()==20 && h.window(100).samples()==1 && h.window(100).intervalMs()==12);
        h.end(t+35*MS); h.start(t+36*MS);
        ok(h.window(1).intervalMs()==5 && h.window(2).workP95()==4);
        for(int limit:new int[]{0,-1,1201})try{h.window(limit);throw new AssertionError();}
            catch(IllegalArgumentException good){checks++;}
        Random rnd=new Random(126600L);
        h = new TickHealth();
        h.start(t=0);
        long[] spans=new long[3600],work=new long[3600];
        for(int i=0;i<spans.length;i++) {
            spans[i]=rnd.nextInt(10,160);
            work[i]=rnd.nextLong(spans[i]+1);
            h.end(t+work[i]*MS);
            h.start(t+=spans[i]*MS);
            if(i%17!=0)continue;
            int k=rnd.nextInt(1,1201), n=Math.min(i+1,k);
            var x=h.window(k);
            long[] a=Arrays.copyOfRange(spans,i-n+1,i+1),b=Arrays.copyOfRange(work,i-n+1,i+1);
            Arrays.sort(a); Arrays.sort(b);
            ok(x.samples()==n && x.gaps()==0);
            ok(x.intervalP95()==a[(int)Math.ceil(n*.95)-1] && x.workP95()==b[(int)Math.ceil(n*.95)-1]);
            ok(x.intervalMax()==a[n-1] && x.workMax()==b[n-1]);
            ok(x.over100()==Arrays.stream(a).filter(v->v>100).count() && x.over53()==Arrays.stream(b).filter(v->v>50).count());
        }
        return checks;
    }
}

package dev.regionforge.core;

import java.util.*;

final class TrackingFrameTest {
    private int assertions;
    private void check(boolean test) {
        if (!test) throw new AssertionError("lost, duplicated or reordered a visibility candidate");
        assertions++;
    }
    private void repeatedLookahead() {
        var viewer=new Object();
        var rows=new Object[129];
        var frame=new TrackingFrame(rows.length);
        for (int i=0;i<rows.length;i++) {
            rows[i]=new Object();
            frame.append(rows[i],600+i,600,false,0L);
        }
        frame.pair(63,rows[63],viewer);
        var visit=frame.select(0,0,16,viewer);
        check(visit.hasNext() && visit.hasNext() && visit.skipped()==63);
        frame.pair(64,rows[64],viewer);
        check(visit.next()==rows[63]);
        // next() must also work when the caller did not use hasNext().
        check(visit.next()==rows[64]);
        frame.pair(96,rows[96],viewer);
        check(visit.hasNext() && visit.skipped()==94);
        frame.validity().invalidate();
        for (int i=96;i<rows.length;i++) check(visit.hasNext() && visit.hasNext() && visit.next()==rows[i]);
        check(!visit.hasNext() && !visit.hasNext() && visit.skipped()==94);
        try {
            visit.next();
            throw new AssertionError("Accepted an exhausted tracking cursor");
        } catch (NoSuchElementException expected) { check(true); }
    }
    int run() {
        repeatedLookahead();
        var random=new Random(117501L);
        Object[] viewers=new Object[84];
        Arrays.setAll(viewers,i->new Object());
        int useful=0;
        for(int sample=0;sample<240;sample++) {
            int size=random.nextInt(32,450);
            double[] x=new double[size],z=new double[size];
            int[] seen=new int[size],paired=new int[size];
            Object[] rows=new Object[size];
            var frame=new TrackingFrame(size);
            for(int i=0;i<size;i++){
                x[i]=random.nextDouble(-500,500);z[i]=random.nextDouble(-500,500);
                seen[i]=random.nextInt(viewers.length);
                rows[i] = Integer.valueOf(i);
                frame.append(rows[i],x[i],z[i],i%19==0,TrackingFrame.mask(viewers[seen[i]]));
                x[i]+=random.nextDouble(-8,8);z[i]+=random.nextDouble(-8,8);
                paired[i]=-1;
            }
            for(int i=0;i<128;i++) {
                int viewer=random.nextInt(viewers.length);
                if(i%3==0) {
                    int late=random.nextInt(size);
                    paired[late]=viewer;
                    frame.pair(late,rows[late],viewers[viewer]);
                }
                double px=random.nextDouble(-500,500),pz=random.nextDouble(-500,500);
                double limit=16*random.nextInt(1,34);
                var cursor=frame.select(px,pz,limit,viewers[viewer]);
                int last=-1,kept=0;
                while(cursor.hasNext()){
                    int index=(Integer)cursor.next();
                    check(index>last);
                    for (int j=last+1;j<index;j++)
                        check(j%19!=0&&seen[j]!=viewer&&paired[j]!=viewer&&Math.hypot(px-x[j],pz-z[j])>limit);
                    last=index;kept++;
                }
                for(int j=last+1;j<size;j++)
                    check(j%19!=0&&seen[j]!=viewer&&paired[j]!=viewer&&Math.hypot(px-x[j],pz-z[j])>limit);
                check(kept+cursor.skipped()==size);
                useful+=cursor.skipped();
            }
            var active=frame.select(-3000,0,16,viewers[0]);
            check(active.next().equals(0));
            frame.validity().moved(1,-1,9,-9);check(frame.validity().valid());
            frame.validity().moved(1,-1,Math.nextUp(9.0),-9);check(!frame.validity().valid());
            for(int i=1;i<size;i++)check(active.next().equals(i));
            check(!active.hasNext());
        }
        check(useful>1_000_000);
        // Deliberately keep stale viewers and hash collisions. A viewer
        // ever added must not test negative until the next full rebuild.
        var history=new Object[512];
        long bits=0;
        for (int i=0;i<history.length;i++) {
            history[i]=new Object();
            check(!TrackingFrame.mightSee(0,history[i]));
            bits |= TrackingFrame.mask(history[i]);
            for (int j=0;j<=i;j++) check(TrackingFrame.mightSee(bits,history[j]));
        }
        check(TrackingFrame.mightSee(-1L,new Object()));
        var a=new Object();var b=new Object();
        var frame=new TrackingFrame(2);
        int slot=frame.append(a,600,-700,false,0L);
        frame.append(b,300,-80,false,0L);
        var viewer=new Object();
        check(!frame.select(0,0,10,viewer).hasNext());
        frame.pair(slot,a,viewer);
        var current=frame.select(0,0,10,viewer);
        check(current.next()==a&&!current.hasNext());
        frame.pair(slot,b,viewer);
        check(!frame.validity().valid());
        var unknown=frame.select(Double.NaN,0,0,viewer);
        check(unknown.next()==a&&unknown.next()==b);
        System.out.println("PASS 30,720 tracking windows, repeated lookahead, direct next, range exits, viewer collisions, late pairs and order");
        return assertions;
    }
}

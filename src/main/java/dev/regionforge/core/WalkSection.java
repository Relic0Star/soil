package dev.regionforge.core;

import java.util.concurrent.atomic.AtomicInteger;

/** Stateless 3 x 3 x 3 scan, excluding the center column. */
public final class WalkSection {
    private WalkSection() {}
    public static boolean interior(int x,int y,int z) {
        return (x&15)!=0 && (x&15)!=15 && (y&15)!=0 && (y&15)!=15 && (z&15)!=0 && (z&15)!=15;
    }

    @FunctionalInterface public interface Read<S> { S at(int x,int y,int z); }
    @FunctionalInterface public interface Safe<S> { boolean at(S state,int x,int y,int z); }

    /**
     * The caller proves that all positions belong to this section and that
     * a positive test depends only on state identity. No negative result is
     * cached. An unknown state returns control to the complete game scan.
     */
    public static <S> boolean clear(int x,int y,int z,Read<S> read,Safe<S> safe) {
        S a=null,b=null,c=null;
        for(int dx=-1;dx<=1;dx++)for(int dy=-1;dy<=1;dy++)for(int dz=-1;dz<=1;dz++){
            if(dx==0&&dz==0)continue;
            int px=x+dx,py=y+dy,pz=z+dz;
            S state=read.at(px&15,py&15,pz&15);
            if(state==null)return false;
            if(state==a || state==b || state==c)continue;
            if(!safe.at(state,px,py,pz))return false;
            c=b;b=a;a=state;
        }
        return true;
    }

    /** The first 128 successes still run the stock check. A mismatch disables
     * the shortcut for this engine, even after a mode switch. */
    public static final class Witness {
        private static final int LIMIT=128;
        private final AtomicInteger reserved=new AtomicInteger(), checked=new AtomicInteger();
        private volatile boolean failed;
        public boolean checkNext() {
            return !failed && reserved.get()<LIMIT && reserved.getAndIncrement()<LIMIT;
        }
        public void complete(boolean equal) {
            if(!equal)failed=true;
            checked.incrementAndGet();
        }
        // First acquire the last completion. Its failure flag (and those of
        // every preceding completion) must be visible before approving a skip.
        public boolean ready() { return checked.get()==LIMIT && !failed; }
        public boolean healthy() { return !failed; }
        public int checked() { return checked.get(); }
    }
}

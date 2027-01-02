package dev.regionforge.core;

/** Stateless 3 x 3 x 3 scan, excluding the center column. */
public final class WalkSection {
    private WalkSection() {}
    public static boolean inColumn(int x,int z) {
        return (x&15)!=0 && (x&15)!=15 && (z&15)!=0 && (z&15)!=15;
    }
    public static boolean singleSection(int y) {
        return (y&15)!=0 && (y&15)!=15;
    }
    public static boolean interior(int x,int y,int z) {
        return inColumn(x,z) && singleSection(y);
    }

    @FunctionalInterface public interface Read<S> { S at(int x,int y,int z); }
    @FunctionalInterface public interface Safe<S> { boolean at(S state,int x,int y,int z); }

    /** Both readers belong to one loaded chunk, at y - 1 and y + 1 respectively. */
    public static <S> boolean clear(int x,int y,int z,Read<S> lower,Read<S> upper,Safe<S> safe) {
        if(lower==upper)return clear(x,y,z,lower,safe);
        // With a vertical crossing the upper rows wrap to local Y 0 or 0..1.
        int lastUpper=(y+1)&15;
        return clear(x,y,z,(px,py,pz)->(py<=lastUpper?upper:lower).at(px,py,pz),safe);
    }

    /**
     * The caller supplies a reader for the entire neighborhood and proves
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
}

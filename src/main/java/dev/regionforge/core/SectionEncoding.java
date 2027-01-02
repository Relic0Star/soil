package dev.regionforge.core;

import java.util.function.IntUnaryOperator;

/** Temporary numeric IDs only, during a single owner-thread section pack. */
public final class SectionEncoding {
    private SectionEncoding() {}

    /**
     * The output palette must see first occurrences in native cell order.
     * Cache its numeric answer, never the input palette or block objects.
     * Decline global IDs before making even one callback or changing a cell.
     */
    public static boolean remap(int[] ids,IntUnaryOperator insert) {
        if (ids.length!=4096) return false;
        int mask=0;
        for (int id:ids) mask|=id;
        if ((mask&~255)!=0) return false;
        // Zero means unseen, including for an output palette whose first ID is 0.
        int[] map=new int[mask+1];
        for (int i=0;i<ids.length;i++) {
            int id=ids[i];
            int value=map[id];
            if (value==0) {
                value=insert.applyAsInt(id)+1;
                map[id]=value;
            }
            ids[i]=value-1;
        }
        return true;
    }

    /** Match the low four bits and little-endian cell order of the vanilla constructor. */
    public static long[] pack4(int[] ids) {
        if (ids.length!=4096) return null;
        long[] result=new long[256];
        for (int i=0;i<result.length;i++) {
            int base=i<<4;
            result[i]=Integer.toUnsignedLong(half(ids,base))|((long)half(ids,base+8)<<32);
        }
        return result;
    }

    private static int half(int[] a,int n) {
        return (a[n]&15)|((a[n+1]&15)<<4)|((a[n+2]&15)<<8)|((a[n+3]&15)<<12)
                |((a[n+4]&15)<<16)|((a[n+5]&15)<<20)|((a[n+6]&15)<<24)|(a[n+7]<<28);
    }
}

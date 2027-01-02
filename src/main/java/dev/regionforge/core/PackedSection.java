package dev.regionforge.core;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Detached data only. No world, NBT, palette, registry or block references.
 * A reader holds the immutable plan even if that slot changes immediately. */
public final class PackedSection {
    private static final int BLOCKS=4096;
    private final long[] raw;
    private final int bits;
    // Low 13 bits hold a count including 4096, high bits the first position.
    private final int[] bins;
    private final byte[] keys;
    private int size;

    private PackedSection(int bits,long[] input) {
        this.bits=bits;
        raw=input.clone();
        bins=new int[1<<bits];
        keys=new byte[bins.length];
    }
    private boolean countAll(int width) {
        int position=0, per=64/bits, mask=bins.length-1;
        for(long packed:raw) {
            int n=Math.min(per,BLOCKS-position);
            for(int j=0;j<n;j++,position++,packed>>>=bits) {
                int id=((int)packed)&mask;
                if(id>=width)return false;
                if(bins[id]==0){
                    keys[size++]=(byte)id;
                    bins[id]=position<<13;
                }
                bins[id]++;
            }
        }
        return position==BLOCKS;
    }
    public int size() { return size; }
    public int key(int index) { return keys[index]; }
    public int first(int id) { return bins[id]>>>13; }
    public int count(int id) { return bins[id]&8191; }

    public static final class Cache {
        private final AtomicReferenceArray<PackedSection> slots;
        public Cache(int capacity) {
            if(capacity<1 || capacity>2048 || Integer.bitCount(capacity)!=1)throw new IllegalArgumentException("capacity");
            slots=new AtomicReferenceArray<>(capacity);
        }
        private int index(long[] raw) {
            int hash=Arrays.hashCode(raw);
            return (hash^(hash>>>16)) & (slots.length()-1);
        }
        private static boolean matches(PackedSection hit, int bits, long[] raw) {
            return hit!=null && hit.bits==bits && Arrays.equals(hit.raw,raw);
        }
        private static int words(int bits) {
            int per=64/bits;
            return (BLOCKS+per-1)/per;
        }
        public boolean offer(int width,long[] raw) {
            if(width<2 || width>64)return false;
            int bits=width<=16?4:width<=32?5:6;
            if(raw.length!=words(bits))return false;
            int slot=index(raw);
            var entry=slots.get(slot);
            if(matches(entry,bits,raw)) {
                for(int i=0;i<entry.size;i++)if(entry.keys[i]>=width)return false;
                return true;
            }
            var plan=new PackedSection(bits,raw);
            if(!plan.countAll(width))return false;
            slots.set(slot,plan);
            return true;
        }
        public PackedSection lookup(int bits,long[] raw) {
            if(bits<4 || bits>6 || raw.length!=words(bits))return null;
            var entry=slots.get(index(raw));
            return matches(entry,bits,raw)?entry:null;
        }
    }
}

import dev.regionforge.runtime.PreparedSections;
import dev.regionforge.runtime.SectionCounters;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.util.*;
import java.util.function.IntConsumer;
import net.minecraft.nbt.*;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.PalettedContainer;

/** Pure Java invocation against the locally named Forge jar. No server,
 * registry, command or world is needed. */
public final class PreparedCheck {
    private static void require(boolean value) { if(!value)throw new AssertionError(); }
    private static Optional<CompoundTag> tag(long[] words,int size) {
        var palette=new ListTag();
        for(int i=0;i<size;i++)palette.add(new CompoundTag());
        var blocks=new CompoundTag();
        blocks.put("palette",palette);
        blocks.putLongArray("data",words);
        var section=new CompoundTag();
        section.put("block_states",blocks);
        var sections=new ListTag();
        sections.add(section);
        var root=new CompoundTag();
        root.put("sections",sections);
        return Optional.of(root);
    }
    private static long[] raw(int bits,int count,Random r) {
        var input=new SimpleBitStorage(bits,4096);
        for(int i=0;i<4096;i++)input.set(i,r.nextInt(5)==0?r.nextInt(count):0);
        return input.getRaw();
    }
    private static final SectionCounters totals=new SectionCounters();
    private static int call(PreparedSections prepared,SimpleBitStorage input,int salt) {
        var expected=new Int2IntOpenHashMap();
        input.getAll(i->expected.addTo(i,1));
        // Different current palettes must never share resolved block values.
        var order=new ArrayList<Long>();
        expected.int2IntEntrySet().forEach(entry->order.add(((long)(entry.getIntKey()^salt)<<32)+entry.getIntValue()));
        var got=new ArrayList<Long>();
        PalettedContainer.CountConsumer<Integer> target=(v,count)->got.add(((long)v<<32)+count);
        var table=totals.table();
        IntConsumer original=id->table.addTo(id,1);
        boolean handled=prepared.use(input,original,i->input.get(i)^salt,target,totals);
        if(!handled)input.getAll(original);
        int direct=got.size();
        table.int2IntEntrySet().forEach(entry->target.accept(entry.getIntKey()^salt,entry.getIntValue()));
        require(order.equals(got));
        return !handled?0:direct==0?1:2;
    }
    public static void main(String[] args) {
        var prepared=new PreparedSections();
        prepared.setEnabled(true);
        var feed=prepared.decoder();
        var rng=new Random(550077L);
        int matches=0;
        for(int i=0;i<1024;i++) {
            int size=2+rng.nextInt(63),bits=size<=16?4:size<=32?5:6;
            long[] words=raw(bits,size,rng),saved=words.clone();
            feed.accept(tag(words,size));
            words[0]^=1;
            var input=new SimpleBitStorage(bits,4096,saved);
            require(call(prepared,input,i+1000)==(i<128?1:2));
            require(call(prepared,new SimpleBitStorage(bits,4096,words),i+4000)==0);
            matches++;
        }
        var previous=raw(4,9,rng);
        feed.accept(tag(previous,9));
        prepared.setEnabled(false);
        require(prepared.decoder()==null);
        prepared.setEnabled(true);
        feed.accept(tag(previous,9));
        require(call(prepared,new SimpleBitStorage(4,4096,previous),39)==0);
        require(prepared.healthy() && prepared.status(true).contains("preparedUsed=896 "));
        // Force a genuine mismatch on the first verification. The original
        // table must still see the observed IDs. The optimization stays off.
        var fault=new PreparedSections();fault.setEnabled(true);
        fault.decoder().accept(tag(previous,9));
        var broken=new SimpleBitStorage(4,4096,previous){
            @Override public void getAll(IntConsumer visitor) {
                for(int i=0;i<4096;i++)visitor.accept(1);
            }
        };
        require(call(fault,broken,17)==1 && !fault.healthy());
        fault.setEnabled(false);fault.setEnabled(true);
        require(fault.decoder()==null && !fault.healthy());
        var small=new PreparedSections();small.setEnabled(true);
        small.decoder().accept(tag(new long[1],3));
        small.decoder().accept(tag(previous,1));
        small.decoder().accept(tag(previous,65));
        require(call(small,new SimpleBitStorage(4,4096,previous),0)==0);
        System.out.println("PASS "+matches+" Forge histograms, 1024 changed inputs, callback order, obsolete decoder and forced mismatch");
        System.out.println(prepared.status(true));
    }
}

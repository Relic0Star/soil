package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.BlockPages;
import dev.regionforge.core.SectionEncoding;
import java.util.function.IntUnaryOperator;
import dev.regionforge.core.TickIndex;
import dev.regionforge.runtime.RandomTicks;
import net.minecraft.world.level.block.state.BlockState;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.core.IdMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import java.util.List;
import java.util.Optional;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import java.util.function.IntConsumer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

/** Only cache decoded, registry-owned BlockStates from the stock strategy.
 * The palette remains the sole writer. Both normal and unchecked writes
 * converge at the private index operations. Discard decoded states on every edit.
 * Point writes mark the affected cell as requiring the native random tick loop.
 * Resize and bulk operations retire both caches, on entry and on return. */
@Mixin(value=PalettedContainer.class,remap=false)
abstract class BlockPageMixin<T> implements RandomTicks.Indexed {
    @Shadow @Final private PalettedContainer.Strategy f_188033_;
    @Shadow protected abstract T m_63085_(int index);
    @Unique private volatile BlockPages.Page regionforge$page;
    @Unique private int regionforge$reads;
    @Unique private volatile TickIndex.Page regionforge$index;

    @Override public long regionforge$advance(TickIndex index,int seed,int speed) {
        if (f_188033_!=PalettedContainer.Strategy.SECTION_STATES) return -1;
        var page=regionforge$index;
        if (page==null || page.detached()) {
            page=index.open();
            if (page==null) return -1;
            // Publish before the first read. A write during the scan
            // detaches this generation. Partial results are never readable.
            regionforge$index=page;
            if (!page.fill(i->RandomTicks.active((BlockState)m_63085_(i)))) return -1;
        }
        return page.advance(seed,speed);
    }

    // The standard block codec represents a single entry with no packed
    // longs. Prove that the palette cannot contain a different entry under
    // the same threading detector as pack(). Extra or unused palette entries
    // are conservative misses. Mixed palettes continue through pack(), with
    // the numeric conversion and four-bit packing controlled independently.
    @Inject(method="m_188064_",at=@At("HEAD"),cancellable=true,require=0)
    @SuppressWarnings("unchecked")
    private void regionforge$pack(IdMap<T> registry, PalettedContainer.Strategy strategy,
                                  CallbackInfoReturnable<PalettedContainerRO.PackedData<T>> result) {
        if (!regionforge$stockEncoding(registry,strategy)) return;
        var engine=RegionForge.engine();
        if (engine==null || !engine.packUniformSections()) return;
        var self=(PalettedContainer<T>)(Object)this;
        self.acquire();
        try {
            T first=m_63085_(0);
            boolean uniform=first!=null && !self.maybeHas(other->other!=first);
            engine.packedSection(uniform);
            if (uniform) result.setReturnValue(new PalettedContainerRO.PackedData<>(List.of(first),Optional.empty()));
        } finally {
            self.release();
        }
    }

    // Replace only the temporary integer conversion of pack(). The game has
    // already acquired its detector, unpacked the storage and constructed the
    // target palette. Keep the native converter and palette order intact.
    @Shadow private static void m_198189_(int[] ids,IntUnaryOperator convert) {
        throw new AssertionError("Shadow");
    }

    @Unique private boolean regionforge$stockEncoding(IdMap<T> registry, PalettedContainer.Strategy strategy) {
        return strategy==PalettedContainer.Strategy.SECTION_STATES && strategy==f_188033_
                && registry==(Object)Block.BLOCK_STATE_REGISTRY && ((Object)this).getClass()==PalettedContainer.class;
    }

    @Redirect(method="m_188064_", require=0, at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/chunk/PalettedContainer;m_198189_([ILjava/util/function/IntUnaryOperator;)V"))
    private void regionforge$translate(int[] ids,IntUnaryOperator convert,IdMap<T> registry,PalettedContainer.Strategy strategy) {
        if (regionforge$stockEncoding(registry,strategy)) {
            var engine=RegionForge.engine();
            if (engine!=null && engine.packMixedSections() && SectionEncoding.remap(ids,convert)) {
                engine.convertedSection();
                return;
            }
        }
        m_198189_(ids,convert);
    }

    @Redirect(method="m_188064_", require=0, at=@At(value="NEW",
            target="(II[I)Lnet/minecraft/util/SimpleBitStorage;"))
    private SimpleBitStorage regionforge$compact(int bits,int size,int[] ids,
                                                IdMap<T> registry,PalettedContainer.Strategy strategy) {
        if (bits==4 && size==4096 && ids.length==4096 && regionforge$stockEncoding(registry,strategy)) {
            var engine=RegionForge.engine();
            if (engine!=null && engine.packMixedSections()) {
                var storage=new SimpleBitStorage(bits,size,SectionEncoding.pack4(ids));
                engine.compactedSection();
                return storage;
            }
        }
        return new SimpleBitStorage(bits,size,ids);
    }

    // The original loop, callback, block and fluid semantics stay intact.
    // Only the temporary count table in a vanilla block recount is eligible.
    // Single-value sections use the direct branch and never allocate a map.
    @Redirect(method="m_63099_", require=0, at=@At(value="NEW",
            target="()Lit/unimi/dsi/fastutil/ints/Int2IntOpenHashMap;"))
    private Int2IntOpenHashMap regionforge$sectionCounts(PalettedContainer.CountConsumer<T> consumer) {
        if (regionforge$vanillaCounter(consumer)) {
            var engine = RegionForge.engine();
            if (engine != null && engine.paletteCounts()) return engine.sectionCounters.table();
        }
        return new Int2IntOpenHashMap();
    }

    @Unique private boolean regionforge$vanillaCounter(PalettedContainer.CountConsumer<T> consumer) {
        return f_188033_ == PalettedContainer.Strategy.SECTION_STATES
                && ((Object)this).getClass()==PalettedContainer.class && consumer != null
                && consumer.getClass().getName().equals("net.minecraft.world.level.chunk.LevelChunkSection$1BlockCounter");
    }

    // No live palette goes to the decoder. A hit substitutes only the
    // histogram loop. Re-resolve a representative of each id here, on the
    // original caller. The original empty table has no callbacks to repeat.
    @Redirect(method="m_63099_",require=0,at=@At(value="INVOKE",
            target="Lnet/minecraft/util/BitStorage;m_13519_(Ljava/util/function/IntConsumer;)V"))
    private void regionforge$prepared(BitStorage input, IntConsumer original,
                                      PalettedContainer.CountConsumer<T> target) {
        if (input.getClass()==SimpleBitStorage.class && input.getSize()==4096 && regionforge$vanillaCounter(target)) {
            var engine=RegionForge.engine();
            if (engine!=null && engine.prepareCounts()
                    && engine.preparedSections.use(input,original,this::m_63085_,target,engine.sectionCounters)) return;
        }
        input.getAll(original);
    }

    @Unique private void regionforge$forget(int position) {
        var index=regionforge$index;
        if (index!=null) {
            var engine=position>=0 ? RegionForge.engine() : null;
            if (engine==null || !engine.tickIndex.changed(index,position)) {
                regionforge$index=null;
                index.detach();
            }
        }
        var page = regionforge$page;
        if (page!=null) {
            regionforge$page = null;
            page.detach();
        }
    }

    @Inject(method="m_63096_",at={@At("HEAD"),@At("RETURN")},require=2)
    private void regionforge$change(int pos,T value,CallbackInfoReturnable<T> ci) { regionforge$forget(pos); }

    @Inject(method="m_7248_",at={@At("HEAD"),@At("RETURN")},require=2)
    private void regionforge$resize(CallbackInfoReturnable<?> ci) { regionforge$forget(-1); }

    @Inject(method="m_63132_",at={@At("HEAD"),@At("RETURN")},require=2)
    private void regionforge$replace(int pos,T value,CallbackInfo ci) { regionforge$forget(pos); }

    @Inject(method="m_63118_",at={@At("HEAD"),@At("RETURN")},require=2)
    private void regionforge$reload(CallbackInfo ci) { regionforge$forget(-1); }

    @Redirect(method="m_63087_",require=0,at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/chunk/PalettedContainer;m_63085_(I)Ljava/lang/Object;"))
    @SuppressWarnings("unchecked")
    private T regionforge$entry(PalettedContainer<T> self,int index) {
        if (index<0 || index>=BlockPages.SIZE) return m_63085_(index);
        var page = regionforge$page;
        Object[] cells = page==null ? null : page.cells();
        if (cells!=null) {
            Object value = page.read(cells,index);
            if (value!=null) return (T)value;
        } else {
            page=regionforge$cold(self,page);
            if (page==null) return m_63085_(index);
            cells=page.cells();
            if (cells==null) return m_63085_(index);
        }
        // Capture the published generation before decoding. If a write
        // detaches it, a late result can only reach the obsolete array.
        T original=m_63085_(index);
        page.remember(cells,index,original);
        return original;
    }

    @Unique private BlockPages.Page regionforge$cold(PalettedContainer<T> self,BlockPages.Page retired) {
        if (f_188033_!=PalettedContainer.Strategy.SECTION_STATES || self.getClass()!=PalettedContainer.class) return null;
        var engine=RegionForge.engine();
        if (engine==null || !engine.blockPages.ownerEnabled()) return null;
        // Only the owner admits pages. A retired page can never be refilled.
        if (retired!=null && regionforge$page==retired) regionforge$page=null;
        if (++regionforge$reads<BlockPages.WARMUP) return null;
        regionforge$reads=0;
        return regionforge$page=engine.blockPages.open();
    }
}

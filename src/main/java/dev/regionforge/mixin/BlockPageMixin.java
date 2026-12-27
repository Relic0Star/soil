package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.BlockPages;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

/** Only cache decoded, registry-owned BlockStates from the stock strategy.
 * The palette remains the sole writer. Both normal and unchecked writes
 * converge at the private index operations. Invalidate all entries before
 * changing an ID, resizing the palette or replacing it from a network buffer.
 * A second invalidation drops any lookup that started during a mutation. */
@Mixin(value=PalettedContainer.class,remap=false)
abstract class BlockPageMixin<T> {
    @Shadow @Final private PalettedContainer.Strategy f_188033_;
    @Shadow protected abstract T m_63085_(int index);
    @Unique private volatile BlockPages.Page regionforge$page;
    @Unique private int regionforge$reads;

    @Unique private void regionforge$forget() {
        var page = regionforge$page;
        if (page!=null) {
            regionforge$page = null;
            page.detach();
        }
    }

    @Inject(method={"m_63096_","m_7248_"},at={@At("HEAD"),@At("RETURN")},require=4)
    private void regionforge$change(CallbackInfoReturnable<?> ci) { regionforge$forget(); }

    @Inject(method={"m_63132_","m_63118_"},at={@At("HEAD"),@At("RETURN")},require=4)
    private void regionforge$replace(CallbackInfo ci) { regionforge$forget(); }

    @Redirect(method="m_63087_",require=0,at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/chunk/PalettedContainer;m_63085_(I)Ljava/lang/Object;"))
    @SuppressWarnings("unchecked")
    private T regionforge$entry(PalettedContainer<T> self,int index) {
        if (index<0 || index>=BlockPages.SIZE) return m_63085_(index);
        var page = regionforge$page;
        if (page!=null) {
            Object[] cells = page.cells();
            if (cells!=null) {
                Object value = page.read(cells,index);
                if (value!=null) return (T)value;
                T original = m_63085_(index);
                page.remember(cells,index,original);
                return original;
            }
        }
        return regionforge$cold(self,index);
    }

    @Unique private T regionforge$cold(PalettedContainer<T> self,int index) {
        if (f_188033_==PalettedContainer.Strategy.SECTION_STATES && self.getClass()==PalettedContainer.class) {
            var engine=RegionForge.engine();
            if (engine!=null && engine.blockPages.ownerEnabled() && ++regionforge$reads>=BlockPages.WARMUP) {
                regionforge$reads=0;
                // Publish an empty page. Never seed a newly published page with
                // data decoded before publication.
                regionforge$page=engine.blockPages.open();
            }
        }
        return m_63085_(index);
    }
}

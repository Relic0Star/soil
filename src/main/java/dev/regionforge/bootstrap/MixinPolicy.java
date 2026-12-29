package dev.regionforge.bootstrap;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.*;
import java.util.*;
import dev.regionforge.core.BootMixins;
import net.minecraftforge.fml.loading.FMLLoader;

/** A boot-time escape hatch, evaluated before loading any game classes. */
public final class MixinPolicy implements IMixinConfigPlugin {
    private final BootMixins plan=discover();

    private static BootMixins discover() {
        if (Boolean.getBoolean("regionforge.bypass")) return BootMixins.BYPASS;
        try {
            var loaded=FMLLoader.getLoadingModList();
            if (loaded!=null) {
                var ids=new ArrayList<String>();
                for (var info:loaded.getMods()) ids.add(info.getModId());
                return BootMixins.inspect(ids);
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // A nonstandard launcher may not expose discovery yet. Keep the
            // pre-existing injections and let the runtime guards decide.
            System.err.println("[RegionForge] Early mod discovery unavailable: "+unavailable.getClass().getSimpleName());
        }
        return BootMixins.UNKNOWN;
    }
    @Override public void onLoad(String mixinPackage) {
        System.out.println("[RegionForge] bootMixins="+plan+" vanillaHooksSkipped="+plan.skipped());
    }
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return plan.apply(mixinClassName); }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo info) {}
    @Override public void postApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo info) {}
}

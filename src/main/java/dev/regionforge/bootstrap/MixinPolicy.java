package dev.regionforge.bootstrap;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.*;
import java.util.*;

/** A boot-time escape hatch, evaluated before loading any game classes. */
public final class MixinPolicy implements IMixinConfigPlugin {
    private final boolean bypass = Boolean.getBoolean("regionforge.bypass");
    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return !bypass; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo info) {}
    @Override public void postApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo info) {}
}

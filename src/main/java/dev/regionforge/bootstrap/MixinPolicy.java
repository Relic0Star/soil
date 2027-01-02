package dev.regionforge.bootstrap;

import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.Opcodes;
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
    @Override public void postApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo info) {
        // Other Mixins can win an optional redirect. Do not infer that an
        // injection succeeded just because its handler method was merged.
        // Keep game classes out of bootstrap and check each caller separately.
        switch (mixinClassName) {
            case "dev.regionforge.mixin.ReadMixin" -> {
                if (NativeRead.worker(target))
                    target.interfaces.add("dev/regionforge/runtime/ChunkReads$NativeWorker");
                else System.out.println("[RegionForge] Custom I/O read task detected. Keeping the original read supplier.");
            }
            case "dev.regionforge.mixin.RegionStorageAccess" -> {
                if (NativeRead.storage(target))
                    target.interfaces.add("dev/regionforge/runtime/ChunkReads$NativeStorage");
                else System.out.println("[RegionForge] Custom region storage read detected. Keeping the original read supplier.");
            }
            case "dev.regionforge.mixin.FallingPacketMixin" -> {
                if (routed(target, "m_8119_", "()V", "landingContext", "landingReplace", "landingSupport", "broadcastLanding"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedFalling");
                else System.out.println("[RegionForge] Landing hooks unavailable. Keeping falling entities on the level owner.");
            }
            case "dev.regionforge.mixin.GravityTickMixin" -> {
                String tick = "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;"
                        + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V";
                if (routed(target, "m_213897_", tick, "startSupport", "fall"))
                    target.interfaces.add("dev/regionforge/runtime/ScheduledCallbacks$ProtectedGravity");
                else System.out.println("[RegionForge] Gravity hooks unavailable. Keeping scheduled gravity on the level owner.");
            }
            case "dev.regionforge.mixin.ItemMergeMixin" -> {
                if (routed(target, "m_8119_", "()V", "itemUpdate", "itemFluid", "itemCurrents",
                        "itemFriction", "itemMergeable", "itemScan", "itemExpire"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedDrop");
                else System.out.println("[RegionForge] Item movement hooks unavailable. Keeping item ticks on the level owner.");
            }
            case "dev.regionforge.mixin.ActorEntityMixin" -> {
                if (routed(target, "m_6075_", "()V", "bodyFluid"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedBody");
                else System.out.println("[RegionForge] Fluid hook unavailable. Keeping entity ticks on the level owner.");
            }
            case "dev.regionforge.mixin.ActorMotionMixin" -> {
                String move = "(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V";
                if (routed(target, "m_6478_", move, "afterFall")
                        && routed(target, "m_6478_", move, 2, "moveFire")
                        && routed(target, "m_6041_", "()F", 2, "speed")
                        && routed(target, "m_20323_", "()V", "eyeHeight", "eyeType")
                        && routed(target, "lambda$isInWall$11", "(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/core/BlockPos;)Z",
                                "wallAir", "wallSuffocates", "wallShape"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedMotion");
                else System.out.println("[RegionForge] Movement hooks incomplete. Keeping entity ticks on the level owner.");
                if (routed(target, "m_20098_", "()F", 2, "jumpFactor"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedJump");
                else System.out.println("[RegionForge] Jump factor hooks incomplete. Keeping living ticks on the level owner.");
            }
            case "dev.regionforge.mixin.ActorCollisionMixin" -> {
                if (routed(target, "computeNext", "()Ljava/lang/Object;", "shape"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedCollision");
                else System.out.println("[RegionForge] Collision hook unavailable. Keeping entity ticks on the level owner.");
            }
            case "dev.regionforge.mixin.ActorTravelMixin" -> {
                String travel = "(Lnet/minecraft/world/phys/Vec3;)V";
                if (routed(target, "m_8119_", "()V", "equipment")
                        && routed(target, "m_6075_", "()V", "livingFire", "livingBreathe")
                        && routed(target, "m_7023_", travel, 2, "travelCheck")
                        && routed(target, "m_7023_", travel, "travelType", "travelFluid", "travelFriction"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedTravel");
                else System.out.println("[RegionForge] Living travel hooks incomplete. Keeping entity ticks on the level owner.");
                if (routed(target, "m_6147_", "()Z", "ladder") && routed(target, "m_6135_", "()V", "jumpEvent")
                        && routed(target, "m_21297_", "(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;", "scaffold"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedClimb");
                else System.out.println("[RegionForge] Climbing hooks incomplete. Keeping living ticks on the level owner.");
            }
            case "dev.regionforge.mixin.ActorPathMixin" -> {
                String type = "Lnet/minecraft/world/level/pathfinder/BlockPathTypes;";
                String direct = "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)" + type;
                String adjacent = "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos$MutableBlockPos;" + type + ")" + type;
                if (routed(target, "m_77643_", direct, "pathBlock", "pathAir", "pathFindable")
                        && routed(target, "m_77643_", direct, 2, "pathFluid")
                        && routed(target, "m_77607_", adjacent, "adjacentBlock", "adjacentFluid"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedPath");
                else System.out.println("[RegionForge] Path hooks incomplete. Keeping modded animal and villager ticks on the level owner.");
            }
            case "dev.regionforge.mixin.ActorWorldMixin" -> {
                if (routed(target, "m_8647_", "(Lnet/minecraft/world/entity/Entity;)V", "ride"))
                    target.interfaces.add("dev/regionforge/runtime/ActorTicks$ProtectedPassengers");
                else System.out.println("[RegionForge] Passenger hook unavailable. Keeping entity ticks on the level owner.");
            }
        }
    }

    private static boolean routed(ClassNode target, String caller, String desc, String... hooks) {
        return routed(target, caller, desc, 1, hooks);
    }

    private static boolean routed(ClassNode target, String caller, String desc, int expected, String... hooks) {
        int[] count = new int[hooks.length];
        for (var method : target.methods) {
            if (!method.name.equals(caller) || !method.desc.equals(desc)) continue;
            for (var insn : method.instructions) {
                if (!(insn instanceof MethodInsnNode call) || !call.owner.equals(target.name)) continue;
                for (int i = 0; i < hooks.length; i++) {
                    String name = "regionforge$" + hooks[i];
                    if (!call.name.equals(name) && !call.name.endsWith("$" + name)) continue;
                    if (!linked(target, call)) return false;
                    count[i]++;
                }
            }
        }
        for (int n : count) if (n != expected) return false;
        return true;
    }

    // A competing transformation can leave a stale call or a same-suffix
    // method. Require a concrete handler with the exact invocation contract.
    private static boolean linked(ClassNode target, MethodInsnNode call) {
        int opcode = call.getOpcode();
        if (call.itf || (opcode != Opcodes.INVOKESTATIC && opcode != Opcodes.INVOKEVIRTUAL
                && opcode != Opcodes.INVOKESPECIAL)) return false;
        for (var method : target.methods) {
            if (!method.name.equals(call.name) || !method.desc.equals(call.desc)) continue;
            return (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0
                    && ((method.access & Opcodes.ACC_STATIC) != 0) == (opcode == Opcodes.INVOKESTATIC);
        }
        return false;
    }
}

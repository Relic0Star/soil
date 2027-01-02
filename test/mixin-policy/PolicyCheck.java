import dev.regionforge.bootstrap.MixinPolicy;
import java.io.IOException;
import java.util.*;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

/** Exercise the real postApply router on ASM trees without loading a game class. */
public final class PolicyCheck {
    private static final String ENTITY = "net/minecraft/world/entity/Entity";
    private static final String DROP = "net/minecraft/world/entity/item/ItemEntity";
    private static final String FALLING = "net/minecraft/world/entity/item/FallingBlockEntity";
    private static final String GRAVITY = "net/minecraft/world/level/block/FallingBlock";
    private static final String MOVE = "(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V";
    private static final String TRAVEL = "(Lnet/minecraft/world/phys/Vec3;)V";
    private static final String WALL = "(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/core/BlockPos;)Z";
    private static final String WALK = "net/minecraft/world/level/pathfinder/WalkNodeEvaluator";
    private static final String MARKER = "dev/regionforge/runtime/ActorTicks$Protected";
    private static final String KEEP = "test/ExistingInterface";

    private record Site(String caller, String desc, String hook) {}

    private enum Change { INTACT, OMIT, DUPLICATE, FOREIGN_OWNER, WRONG_OVERLOAD, OTHER_METHOD, OTHER_HOOK,
        MISSING_HANDLER, WRONG_SIGNATURE, WRONG_OPCODE, LOOKALIKE, ABSTRACT_HANDLER, NATIVE_HANDLER, INTERFACE_CALL }

    private static MethodNode method(ClassNode target, String name, String desc) {
        for (var candidate : target.methods)
            if (candidate.name.equals(name) && candidate.desc.equals(desc)) return candidate;
        int access = Opcodes.ACC_PUBLIC | (WALK.equals(target.name) ? Opcodes.ACC_STATIC : 0);
        var node = new MethodNode(access, name, desc, null, null);
        target.methods.add(node);
        return node;
    }

    // Read real handler descriptors without defining the Mixin classes. Expected
    // caller names, descriptors and multiplicities are independent test inputs.
    private static Map<String, String> signatures(String mixin) throws IOException {
        var type = new ClassNode();
        String resource = "/dev/regionforge/mixin/" + mixin + ".class";
        try (var in = PolicyCheck.class.getResourceAsStream(resource)) {
            if (in == null) throw new AssertionError("Missing " + resource);
            new ClassReader(in).accept(type, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        var result = new HashMap<String, String>();
        for (var method : type.methods)
            if (method.name.startsWith("regionforge$")) result.put(method.name, method.desc);
        return result;
    }

    private static void check(MixinPolicy policy, String owner, String mixin, String marker,
                              Map<String, String> signatures, List<Site> sites, int index, Change change) {
        var node = new ClassNode();
        node.name = owner;
        node.interfaces.add(KEEP);
        for (int i = 0; i < sites.size(); i++) {
            Site site = sites.get(i);
            Change edit = index == i ? change : Change.INTACT;
            String handler = "regionforge$" + site.hook;
            String signature = Objects.requireNonNull(signatures.get(handler), mixin + "." + handler);
            String hook = "redirect$abc000$" + handler;
            if (edit == Change.LOOKALIKE) hook = "redirect$abc000$other" + handler;
            // Leave the merged handler in place even if the invocation is lost.
            var declared = method(node, hook, signature);
            if (edit == Change.ABSTRACT_HANDLER) declared.access |= Opcodes.ACC_ABSTRACT;
            if (edit == Change.NATIVE_HANDLER) declared.access |= Opcodes.ACC_NATIVE;
            MethodNode caller = method(node, site.caller, site.desc);
            if (edit == Change.OMIT) continue;
            if (edit == Change.WRONG_OVERLOAD) caller = method(node, site.caller, "(I" + site.desc.substring(1));
            if (edit == Change.OTHER_METHOD) caller = method(node, "otherCaller", site.desc);
            if (edit == Change.OTHER_HOOK) hook += "Other";
            if (edit == Change.MISSING_HANDLER) hook = "redirect$lost$" + handler;
            if (edit == Change.WRONG_SIGNATURE) signature = "(I" + signature.substring(1);
            String receiver = edit == Change.FOREIGN_OWNER ? "test/OtherOwner" : owner;
            boolean isStatic = WALK.equals(owner) ^ (edit == Change.WRONG_OPCODE);
            for (int n = 0; n < (edit == Change.DUPLICATE ? 2 : 1); n++)
                caller.instructions.add(new MethodInsnNode(isStatic ? Opcodes.INVOKESTATIC : Opcodes.INVOKEVIRTUAL,
                        receiver, hook, signature, edit == Change.INTERFACE_CALL));
        }
        policy.postApply(owner.replace('/', '.'), node, "dev.regionforge.mixin." + mixin, null);
        var expected = change == Change.INTACT ? List.of(KEEP, marker.contains("/") ? marker : MARKER + marker) : List.of(KEEP);
        if (!node.interfaces.equals(expected))
            throw new AssertionError(mixin + " " + change + " site " + index
                    + (index < 0 ? "" : " " + sites.get(index).hook) + " expected " + expected + " got " + node.interfaces);
    }

    private static void suite(MixinPolicy policy, String owner, String mixin, String marker, List<Site> sites) throws IOException {
        var signatures = signatures(mixin);
        check(policy, owner, mixin, marker, signatures, sites, -1, Change.INTACT);
        int count = 1;
        for (int i = 0; i < sites.size(); i++) for (var change : Change.values()) {
            if (change == Change.INTACT) continue;
            check(policy, owner, mixin, marker, signatures, sites, i, change);
            count++;
        }
        System.out.println("PASS " + mixin + " " + count + " cases " + marker);
    }

    public static void main(String[] args) throws IOException {
        for (String resource : List.of(ENTITY + ".class", DROP + ".class", FALLING + ".class", GRAVITY + ".class",
                WALK + ".class", "net/minecraftforge/fml/loading/FMLLoader.class"))
            if (ClassLoader.getSystemResource(resource) != null) throw new AssertionError("Unexpected runtime " + resource);
        if (!Boolean.getBoolean("regionforge.bypass")) throw new AssertionError("Forge discovery must be disabled");
        var policy = new MixinPolicy();
        suite(policy, FALLING, "FallingPacketMixin", "Falling", List.of(
                "landingContext", "landingReplace", "landingSupport", "broadcastLanding")
                .stream().map(name -> new Site("m_8119_", "()V", name)).toList());
        String tick = "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;"
                + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V";
        suite(policy, GRAVITY, "GravityTickMixin", "dev/regionforge/runtime/ScheduledCallbacks$ProtectedGravity",
                List.of(new Site("m_213897_", tick, "startSupport"), new Site("m_213897_", tick, "fall")));
        suite(policy, DROP, "ItemMergeMixin", "Drop", List.of(
                "itemUpdate", "itemFluid", "itemCurrents", "itemFriction", "itemMergeable", "itemScan", "itemExpire")
                .stream().map(name -> new Site("m_8119_", "()V", name)).toList());
        suite(policy, ENTITY, "ActorEntityMixin", "Body", List.of(new Site("m_6075_", "()V", "bodyFluid")));
        String pathType = "Lnet/minecraft/world/level/pathfinder/BlockPathTypes;";
        String direct = "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)" + pathType;
        String adjacent = "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos$MutableBlockPos;" + pathType + ")" + pathType;
        var fluid = new Site("m_77643_", direct, "pathFluid");
        suite(policy, WALK, "ActorPathMixin", "Path", List.of(
                new Site("m_77643_", direct, "pathBlock"), new Site("m_77643_", direct, "pathAir"), fluid,
                new Site("m_77643_", direct, "pathFindable"), fluid,
                new Site("m_77607_", adjacent, "adjacentBlock"), new Site("m_77607_", adjacent, "adjacentFluid")));
        var fire = new Site("m_6478_", MOVE, "moveFire");
        var speed = new Site("m_6041_", "()F", "speed");
        var jump = new Site("m_20098_", "()F", "jumpFactor");
        suite(policy, ENTITY, "ActorMotionMixin", "Jump", List.of(jump, jump));
        suite(policy, ENTITY, "ActorMotionMixin", "Motion", List.of(
                new Site("m_6478_", MOVE, "afterFall"), fire, fire, speed, speed,
                new Site("m_20323_", "()V", "eyeHeight"), new Site("m_20323_", "()V", "eyeType"),
                new Site("lambda$isInWall$11", WALL, "wallAir"), new Site("lambda$isInWall$11", WALL, "wallSuffocates"),
                new Site("lambda$isInWall$11", WALL, "wallShape")));
        suite(policy, "net/minecraft/world/level/BlockCollisions", "ActorCollisionMixin", "Collision",
                List.of(new Site("computeNext", "()Ljava/lang/Object;", "shape")));
        var fluidCheck = new Site("m_7023_", TRAVEL, "travelCheck");
        suite(policy, "net/minecraft/world/entity/LivingEntity", "ActorTravelMixin", "Climb", List.of(
                new Site("m_6147_", "()Z", "ladder"),
                new Site("m_21297_", "(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;", "scaffold"),
                new Site("m_6135_", "()V", "jumpEvent")));
        suite(policy, "net/minecraft/world/entity/LivingEntity", "ActorTravelMixin", "Travel", List.of(
                new Site("m_8119_", "()V", "equipment"),
                new Site("m_6075_", "()V", "livingFire"), new Site("m_6075_", "()V", "livingBreathe"),
                fluidCheck, new Site("m_7023_", TRAVEL, "travelType"),
                fluidCheck, new Site("m_7023_", TRAVEL, "travelFluid"), new Site("m_7023_", TRAVEL, "travelFriction")));
        suite(policy, "net/minecraft/server/level/ServerLevel", "ActorWorldMixin", "Passengers",
                List.of(new Site("m_8647_", "(Lnet/minecraft/world/entity/Entity;)V", "ride")));
    }
}

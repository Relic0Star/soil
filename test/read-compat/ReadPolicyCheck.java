import dev.regionforge.bootstrap.MixinPolicy;
import java.util.*;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Read the locked game classes as data only. Test the real postApply decision. */
public final class ReadPolicyCheck {
    private static final String ROOT = "net/minecraft/world/level/chunk/storage/";
    private static final String IO = ROOT + "IOWorker", STORE = ROOT + "RegionFileStorage";
    private static final String TASK = "m_223494_", READ = "m_63706_", LOAD = "m_156587_";
    private static final MixinPolicy POLICY = new MixinPolicy();
    private static int count;

    private static MethodNode find(ClassNode target, String name) {
        return target.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
    }
    private static <T> T first(MethodNode method, Class<T> type) {
        for (var step : method.instructions) if (type.isInstance(step)) return type.cast(step);
        throw new AssertionError(method.name + " has no " + type.getSimpleName());
    }

    // Model only Mixin 0.8.5's two spills and call replacement. The source
    // supplier, its lambda and the storage read come from the local SRG JAR.
    private static void redirect(ClassNode worker) {
        var method = find(worker, LOAD);
        var original = first(method, MethodInsnNode.class);
        if (!original.name.equals("m_63545_")) throw new AssertionError("Unexpected loadAsync");
        var code = new InsnList();
        code.add(new VarInsnNode(ASTORE, 3));
        code.add(new VarInsnNode(ASTORE, 2));
        for (int slot : new int[]{0, 2, 3, 1}) code.add(new VarInsnNode(ALOAD, slot));
        code.add(new MethodInsnNode(INVOKESPECIAL, IO, "redirect$test$regionforge$read",
                "(L" + IO + ";Ljava/util/function/Supplier;Lnet/minecraft/world/level/ChunkPos;)Ljava/util/concurrent/CompletableFuture;", false));
        method.instructions.insertBefore(original, code);
        method.instructions.remove(original);
    }

    private static void check(byte[] bytes, String name, boolean pass, Consumer<ClassNode> edit) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        boolean worker = node.name.equals(IO);
        if (worker) redirect(node);
        edit.accept(node);
        var expected = new ArrayList<>(node.interfaces);
        if (pass) expected.add("dev/regionforge/runtime/ChunkReads$Native" + (worker ? "Worker" : "Storage"));
        POLICY.postApply(node.name.replace('/', '.'), node, "dev.regionforge.mixin." +
                (worker ? "ReadMixin" : "RegionStorageAccess"), null);
        if (!node.interfaces.equals(expected))
            throw new AssertionError(name + " expected " + expected + " got " + node.interfaces);
        count++;
    }

    private static void common(byte[] bytes, String method) {
        check(bytes, method + " unmodified", true, n -> {});
        check(bytes, method + " debug and unrelated method", true, n -> {
            var m = find(n, method);
            var label = new LabelNode();
            m.instructions.insert(label);
            m.instructions.insert(label, new LineNumberNode(123, label));
            m.instructions.insert(label, new FrameNode(F_SAME, 0, null, 0, null));
            m.localVariables = new ArrayList<>();
            n.methods.add(new MethodNode(ACC_PRIVATE, "unrelated", "()V", null, null));
        });
        check(bytes, method + " transformed return", false, n -> {
            var m = find(n, method);
            String type = Type.getReturnType(m.desc).getDescriptor();
            for (var op : m.instructions.toArray()) if (op.getOpcode() == ARETURN)
                m.instructions.insertBefore(op, new MethodInsnNode(INVOKESTATIC, "test/OtherMod", "change", "(" + type + ")" + type, false));
        });
        check(bytes, method + " wrong target", false, n -> first(find(n, method), MethodInsnNode.class).owner = "test/OtherMod");
        check(bytes, method + " wrong target descriptor", false, n -> first(find(n, method), MethodInsnNode.class).desc = "()I");
        check(bytes, method + " changed caller", false, n -> find(n, method).desc = "()V");
        check(bytes, method + " new monitor", false, n -> find(n, method).access |= ACC_SYNCHRONIZED);
        check(bytes, method + " extra instruction", false, n -> find(n, method).instructions.insert(new InsnNode(NOP)));
    }

    public static void main(String[] args) throws Exception {
        if (!Boolean.getBoolean("regionforge.bypass") || ClassLoader.getSystemResource(IO + ".class") != null)
            throw new AssertionError("Use the isolated offline classpath");
        byte[] io, storage;
        try (var jar = new JarFile(args[0])) {
            io = jar.getInputStream(jar.getJarEntry(IO + ".class")).readAllBytes();
            storage = jar.getInputStream(jar.getJarEntry(STORE + ".class")).readAllBytes();
        }
        common(io, LOAD);
        common(io, TASK);
        common(storage, READ);
        for (var data : List.of(io, storage)) {
            String method = data == io ? TASK : READ;
            check(data, method + " changed null branch", false, n -> {
                var m = find(n, method);
                var label = new LabelNode();
                m.instructions.insert(label);
                first(m, JumpInsnNode.class).label = label;
            });
            check(data, method + " changed exception range", false, n -> {
                var handler = find(n, method).tryCatchBlocks.get(0);
                handler.end = handler.handler;
            });
            check(data, method + " new exception handler", false, n -> {
                var handlers = find(n, method).tryCatchBlocks;
                handlers.add(handlers.get(0));
            });
            check(data, method + " wrong owner", false, n -> n.name = "test/Lookalike");
        }
        check(io, "replaced supplier target", false, n -> {
            var lambda = first(find(n, LOAD), InvokeDynamicInsnNode.class);
            var handle = (Handle) lambda.bsmArgs[1];
            lambda.bsmArgs[1] = new Handle(handle.getTag(), handle.getOwner(), "replacement", handle.getDesc(), false);
        });
        check(io, "wrong bootstrap", false, n -> first(find(n, LOAD), InvokeDynamicInsnNode.class).bsm =
                new Handle(H_INVOKESTATIC, "test/OtherMod", "bootstrap", "()V", false));
        check(io, "different receiver local", false, n -> first(find(n, LOAD), VarInsnNode.class).var = 1);
        check(io, "swapped redirect", false, n -> first(find(n, LOAD), MethodInsnNode.class).name = "other$handler");
        check(io, "different pending field", false, n -> first(find(n, TASK), FieldInsnNode.class).name = "otherPending");
        check(storage, "changed close order", false, n -> {
            var m = find(n, READ);
            for (var op : m.instructions) if (op instanceof MethodInsnNode call && call.name.equals("close")) {
                call.name = "flush";
                return;
            }
        });
        System.out.println("PASS native chunk read policy " + count + " cases");
    }
}

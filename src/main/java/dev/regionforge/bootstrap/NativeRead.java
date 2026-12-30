package dev.regionforge.bootstrap;

import java.util.*;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * The detached reader replaces two synchronous methods. Only bypass their
 * complete Forge 47.4.32 implementations. A hook, a different lambda, even
 * a changed null branch must keep the original I/O mailbox supplier.
 * All class names here are bytecode symbols, never live game classes.
 */
final class NativeRead {
    private static final String PREFIX = "net/minecraft/world/level/chunk/storage/";
    private static final String IO = PREFIX + "IOWorker", STORE = PREFIX + "RegionFileStorage";
    private static final String POS = "Lnet/minecraft/world/level/ChunkPos;";
    private static final String TAG = "Lnet/minecraft/nbt/CompoundTag;";
    private static final String EITHER = "com/mojang/datafixers/util/Either";
    private static final String FUTURE = "Ljava/util/concurrent/CompletableFuture;";
    private static final String SUPPLIER = "Ljava/util/function/Supplier;";
    private static final String READ = "(" + POS + ")" + TAG;
    private static final String TASK = "(" + POS + ")L" + EITHER + ";";
    private static final String LOG = "org/slf4j/Logger";
    private static final String THROWABLE = "java/lang/Throwable";

    private NativeRead() {}

    static boolean worker(ClassNode target) {
        if (!IO.equals(target.name)) return false;
        var load = body(target, "m_156587_", "(" + POS + ")" + FUTURE);
        var task = body(target, "m_223494_", TASK);
        if (load == null || task == null || !load.load(0) || !load.load(0) || !load.load(1)
                || !load.supplier()) return false;
        // Mixin 0.8.5 spills receiver and supplier before our instance redirect.
        // Both saved values and the original ChunkPos must reach that call.
        int supplier = load.spill(), receiver = load.spill();
        if (supplier < 2 || receiver < 2 || supplier == receiver || !load.load(0) || !load.load(receiver)
                || !load.load(supplier) || !load.load(1) || !load.redirect() || !load.op(ARETURN) || !load.done(0))
            return false;

        return task.load(0) && task.field(GETFIELD, IO, "f_63519_", "Ljava/util/Map;")
                && task.load(1) && task.call(INVOKEINTERFACE, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;")
                && task.next() instanceof TypeInsnNode cast && cast.getOpcode() == CHECKCAST && cast.desc.equals(IO + "$PendingStore")
                && task.spill() == 2 && task.load(2) && task.jump(IFNULL, 13)
                && task.load(2) && task.field(GETFIELD, IO + "$PendingStore", "f_63565_", TAG) && task.optionalResult()
                && task.load(0) && task.field(GETFIELD, IO, "f_63518_", "L" + STORE + ";") && task.load(1)
                && task.call(INVOKEVIRTUAL, STORE, "m_63706_", READ) && task.spill() == 3
                && task.load(3) && task.optionalResult()
                && task.spill() == 3 && task.field(GETSTATIC, IO, "f_63515_", "L" + LOG + ";")
                && task.next() instanceof LdcInsnNode message && "Failed to read chunk {}".equals(message.cst)
                && task.load(1) && task.load(3)
                && task.call(INVOKEINTERFACE, LOG, "warn", "(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V")
                && task.load(3) && task.call(INVOKESTATIC, EITHER, "right", "(Ljava/lang/Object;)L" + EITHER + ";")
                && task.op(ARETURN) && task.done(1) && task.handler(0, 13, 21, 22, "java/lang/Exception");
    }

    static boolean storage(ClassNode target) {
        if (!STORE.equals(target.name)) return false;
        var read = body(target, "m_63706_", READ);
        return read != null && read.load(0) && read.load(1)
                && read.call(INVOKEVIRTUAL, STORE, "m_63711_", "(" + POS + ")L" + PREFIX + "RegionFile;")
                && read.spill() == 2 && read.load(2) && read.load(1)
                && read.call(INVOKEVIRTUAL, PREFIX + "RegionFile", "m_63645_", "(" + POS + ")Ljava/io/DataInputStream;")
                && read.spill() == 3 && read.load(3) && read.jump(IFNONNULL, 18)
                && read.op(ACONST_NULL) && read.spill() == 4 && read.close(16) && read.load(4) && read.op(ARETURN)
                && read.load(3) && read.call(INVOKESTATIC, "net/minecraft/nbt/NbtIo", "m_128928_", "(Ljava/io/DataInput;)" + TAG)
                && read.spill() == 4 && read.close(25) && read.load(4) && read.op(ARETURN)
                && read.spill() == 4 && read.close(37) && read.jump(GOTO, 37)
                && read.spill() == 5 && read.load(4) && read.load(5)
                && read.call(INVOKEVIRTUAL, THROWABLE, "addSuppressed", "(Ljava/lang/Throwable;)V")
                && read.load(4) && read.op(ATHROW) && read.done(3)
                && read.handler(0, 8, 12, 27, THROWABLE) && read.handler(1, 18, 21, 27, THROWABLE)
                && read.handler(2, 30, 32, 33, THROWABLE);
    }

    private static Code body(ClassNode owner, String name, String desc) {
        for (var m : owner.methods) if (name.equals(m.name) && desc.equals(m.desc)
                && (m.access & (ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE | ACC_SYNCHRONIZED)) == 0) return new Code(m);
        return null;
    }

    // Branch and exception targets are indices among executable instructions.
    // Debug records, frame placement and extra labels cannot change them.
    private static final class Code {
        final List<AbstractInsnNode> steps = new ArrayList<>();
        final Map<LabelNode, Integer> labels = new IdentityHashMap<>();
        final List<TryCatchBlockNode> handlers;
        int cursor;
        Code(MethodNode method) {
            handlers = method.tryCatchBlocks;
            for (var n : method.instructions) {
                if (n instanceof LabelNode label) labels.put(label, steps.size());
                else if (!(n instanceof LineNumberNode || n instanceof FrameNode)) steps.add(n);
            }
        }
        AbstractInsnNode next() { return cursor < steps.size() ? steps.get(cursor++) : null; }
        boolean done(int count) { return cursor == steps.size() && handlers.size() == count; }
        boolean op(int opcode) { return next() instanceof InsnNode n && n.getOpcode() == opcode; }
        boolean load(int slot) { return next() instanceof VarInsnNode n && n.getOpcode() == ALOAD && n.var == slot; }
        int spill() { return next() instanceof VarInsnNode n && n.getOpcode() == ASTORE ? n.var : -1; }
        boolean jump(int opcode, int index) {
            return next() instanceof JumpInsnNode n && n.getOpcode() == opcode && Objects.equals(labels.get(n.label), index);
        }
        boolean field(int opcode, String owner, String name, String desc) {
            return next() instanceof FieldInsnNode n && n.getOpcode() == opcode && owner.equals(n.owner)
                    && name.equals(n.name) && desc.equals(n.desc);
        }
        boolean call(int opcode, String owner, String name, String desc) {
            return next() instanceof MethodInsnNode n && n.getOpcode() == opcode && n.itf == (opcode == INVOKEINTERFACE)
                    && owner.equals(n.owner) && name.equals(n.name) && desc.equals(n.desc);
        }
        boolean handler(int index, int start, int end, int target, String type) {
            var h = handlers.get(index);
            return type.equals(h.type) && Objects.equals(labels.get(h.start), start) && Objects.equals(labels.get(h.end), end)
                    && Objects.equals(labels.get(h.handler), target);
        }
        boolean optionalResult() {
            return call(INVOKESTATIC, "java/util/Optional", "ofNullable", "(Ljava/lang/Object;)Ljava/util/Optional;")
                    && call(INVOKESTATIC, EITHER, "left", "(Ljava/lang/Object;)L" + EITHER + ";") && op(ARETURN);
        }
        boolean close(int skip) {
            return load(3) && jump(IFNULL, skip) && load(3) && call(INVOKEVIRTUAL, "java/io/DataInputStream", "close", "()V");
        }
        boolean redirect() {
            return next() instanceof MethodInsnNode n && (n.getOpcode() == INVOKESPECIAL || n.getOpcode() == INVOKEVIRTUAL)
                    && !n.itf && IO.equals(n.owner) && n.name.endsWith("regionforge$read")
                    && ("(L" + IO + ";" + SUPPLIER + POS + ")" + FUTURE).equals(n.desc);
        }
        boolean supplier() {
            return next() instanceof InvokeDynamicInsnNode n && "get".equals(n.name)
                    && ("(L" + IO + ";" + POS + ")" + SUPPLIER).equals(n.desc)
                    && new Handle(H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
                            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                            + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
                            + "Ljava/lang/invoke/CallSite;", false).equals(n.bsm)
                    && Arrays.equals(n.bsmArgs, new Object[] {Type.getMethodType("()Ljava/lang/Object;"),
                            new Handle(H_INVOKEVIRTUAL, IO, "m_223494_", TASK, false), Type.getMethodType("()L" + EITHER + ";")});
        }
    }
}

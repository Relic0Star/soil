package dev.soil.runtime;

import java.util.*;
import java.util.concurrent.*;
import org.objectweb.asm.*;

/**
 * Observe new pools made by a plugin via the standard Executors factories.
 * No worker is identified by its name, no global pool is shut down, and the
 * original executor and thread factory are returned to the plugin unchanged.
 */
public final class PluginExecutors {
    private static final StackWalker WALKER=StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final Set<String> FACTORIES=Set.of("newCachedThreadPool","newFixedThreadPool","newScheduledThreadPool",
            "newSingleThreadExecutor","newSingleThreadScheduledExecutor","newWorkStealingPool");
    private final Set<ExecutorService> pools=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Timer> timers=Collections.newSetFromMap(new WeakHashMap<>());
    private boolean closed;
    static ExtensionLoader caller() {
        return WALKER.walk(frames->frames.map(f->f.getDeclaringClass().getClassLoader())
                .filter(ExtensionLoader.class::isInstance).map(ExtensionLoader.class::cast).findFirst().orElse(null));
    }
    public static final class OwnedTimer extends Timer {
        public OwnedTimer() { super();register(); }
        public OwnedTimer(boolean daemon) { super(daemon);register(); }
        public OwnedTimer(String name) { super(name);register(); }
        public OwnedTimer(String name,boolean daemon) { super(name,daemon);register(); }
        private void register() {
            var loader=caller();
            if (loader!=null) loader.executors.timer(this);
        }
    }
    private synchronized void timer(Timer value) {
        if (closed) value.cancel();
        else timers.add(value);
    }
    public static void track(ExecutorService service) {
        if (WALKER.getCallerClass().getClassLoader() instanceof ExtensionLoader loader) loader.executors.add(service);
    }
    private void add(ExecutorService service) {
        synchronized(this) {
            if (!closed) {
                if (pools.size()>=32) pools.removeIf(ExecutorService::isTerminated);
                pools.add(service);
                return;
            }
        }
        service.shutdownNow();
    }
    synchronized void open() { closed=false; }
    void stop() {
        List<ExecutorService> copy;
        synchronized(this) {
            closed=true;
            timers.forEach(Timer::cancel);
            timers.clear();
            copy=List.copyOf(pools);
            pools.clear();
        }
        for (var pool:copy) {
            if (pool instanceof ScheduledThreadPoolExecutor queue) {
                queue.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
                queue.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            }
            pool.shutdown();
        }
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(350);
        boolean interrupted=false;
        for (var pool:copy) {
            if (pool.isTerminated()) continue;
            try {
                if (pool.awaitTermination(Math.max(0,end-System.nanoTime()),TimeUnit.NANOSECONDS)) continue;
            } catch (InterruptedException e) { interrupted=true; }
            pool.shutdownNow();
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
    static byte[] observe(byte[] input) {
        var reader=new ClassReader(input);
        var writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        var visitor=new ClassVisitor(Opcodes.ASM9,writer) {
            boolean changed;
            final boolean timers=!"java/util/Timer".equals(reader.getSuperName());
            final String timer=Type.getInternalName(OwnedTimer.class);
            @Override public MethodVisitor visitMethod(int access,String name,String descriptor,String signature,String[] exceptions) {
                var original=super.visitMethod(access,name,descriptor,signature,exceptions);
                return new MethodVisitor(Opcodes.ASM9,original) {
                    @Override public void visitTypeInsn(int opcode,String type) {
                        if (timers && opcode==Opcodes.NEW && type.equals("java/util/Timer")) {
                            super.visitTypeInsn(opcode,timer);
                            changed=true;
                        } else super.visitTypeInsn(opcode,type);
                    }
                    @Override public void visitMethodInsn(int opcode,String owner,String method,String desc,boolean itf) {
                        if (timers && opcode==Opcodes.INVOKESPECIAL && owner.equals("java/util/Timer") && method.equals("<init>"))
                            owner=timer;
                        super.visitMethodInsn(opcode,owner,method,desc,itf);
                        if (opcode!=Opcodes.INVOKESTATIC || !owner.equals("java/util/concurrent/Executors") ||
                                !FACTORIES.contains(method) || !(desc.endsWith(")Ljava/util/concurrent/ExecutorService;") ||
                                desc.endsWith(")Ljava/util/concurrent/ScheduledExecutorService;"))) return;
                        super.visitInsn(Opcodes.DUP);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC,"dev/soil/runtime/PluginExecutors","track",
                                "(Ljava/util/concurrent/ExecutorService;)V",false);
                        changed=true;
                    }
                };
            }
        };
        reader.accept(visitor,0);
        return visitor.changed ? writer.toByteArray() : input;
    }
}

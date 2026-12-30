package dev.soil.runtime;

import org.bukkit.command.CommandSender;
import org.bukkit.command.FormattedCommandAlias;
import org.objectweb.asm.*;

/**
 * Version-pinned adapters for the original, unsigned EssentialsX JARs.
 * Retain the upstream platform checks, command handling and data formats.
 */
public final class EssentialsAccess {
    private static final String MAIN="com.earth2me.essentials.Essentials";
    private static final String LEGACY="802ea30bda460ca4597e818925816933c123b08d8126a814fac28d03a61bf542";
    private static final String CURRENT="0b759026f02f3c547c32886f3666db3c1f94cff73e141ae5648313fd0d0bdfc6";
    private static final String REFLECTIVE_STATE="net/ess3/nms/refl/providers/ReflServerStateProvider";
    private static final String API_STATE="net/ess3/provider/providers/PaperServerStateProvider";
    private static final String ALIASES="net/ess3/nms/refl/providers/ReflFormattedCommandAliasProvider";
    private static final String CONFIG="com/earth2me/essentials/config/EssentialsConfiguration";
    private final boolean legacyProviders;
    private EssentialsAccess(boolean legacyProviders) { this.legacyProviders=legacyProviders; }
    static EssentialsAccess enable(Descriptor entry) throws Exception {
        if (!entry.key().equals("essentials") || !entry.meta().getMain().equals(MAIN)) return null;
        String expected=switch(entry.meta().getVersion()) {
            case "2.20.1" -> LEGACY;
            case "2.21.2" -> CURRENT;
            default -> null;
        };
        if (expected==null || !expected.equals(PluginLibraries.sha(entry.jar()))) return null;
        boolean providers=LEGACY.equals(expected) && !Boolean.getBoolean("soil.plugins.disableLegacyEssentials");
        if (providers) {
            org.bukkit.Bukkit.class.getMethod("isStopping");
            FormattedCommandAlias.class.getDeclaredMethod("buildCommand",CommandSender.class,String.class,String[].class);
            PluginAccess.LOG.info("EssentialsX 2.20.1 adapter active (server state and command aliases)");
        }
        return new EssentialsAccess(providers);
    }
    // Called from EssentialsUpgrade.convertMailList via the plugin class loader.
    // A new install may create userdata only AFTER the first upgrade pass.
    // On its next start a list of modern message records must not be read as
    // List<String>: upstream then saves the empty conversion over live mail.
    public static boolean legacyMail(Object value) {
        if (!(value instanceof java.util.List<?> values) || values.isEmpty()) return false;
        if (values.stream().allMatch(String.class::isInstance)) return true;
        if (!values.stream().allMatch(java.util.Map.class::isInstance))
            PluginAccess.LOG.warning("Not migrating a mixed or unrecognized EssentialsX mailbox. Check the original user data.");
        return false;
    }
    // The upstream checker joins a nested Bukkit job. Shutdown cancels pending
    // jobs before interrupting the pool, so an uninterruptible join can live
    // forever. Keep the plugin's normal result and CompletionException semantics.
    public static Object awaitUpdate(java.util.concurrent.CompletableFuture<?> result) throws InterruptedException {
        try {
            var loader=Thread.currentThread().getContextClassLoader();
            if (loader instanceof ExtensionLoader extension && extension.essentials!=null) return Scheduler.awaitUpdate(result);
            return result.get();
        }
        catch (java.util.concurrent.ExecutionException failure) { return result.join(); }
    }
    private static byte[] updateWait(byte[] bytes) {
        var input=new ClassReader(bytes);
        var out=new ClassWriter(input,0);
        var adapter=new ClassVisitor(Opcodes.ASM9,out) {
            int waits;
            @Override public MethodVisitor visitMethod(int flags,String method,String desc,String sig,String[] exceptions) {
                var visitor=super.visitMethod(flags,method,desc,sig,exceptions);
                if (!method.equals("getVersionMessages")) return visitor;
                return new MethodVisitor(Opcodes.ASM9,visitor) {
                    @Override public void visitMethodInsn(int op,String owner,String method,String desc,boolean itf) {
                        if (op==Opcodes.INVOKEVIRTUAL && owner.equals("java/util/concurrent/CompletableFuture") &&
                                method.equals("join") && desc.equals("()Ljava/lang/Object;")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"dev/soil/runtime/EssentialsAccess","awaitUpdate",
                                    "(Ljava/util/concurrent/CompletableFuture;)Ljava/lang/Object;",false);
                            waits++;
                        } else super.visitMethodInsn(op,owner,method,desc,itf);
                    }
                };
            }
        };
        input.accept(adapter,0);
        if (adapter.waits!=2) throw new IllegalStateException("Unexpected EssentialsX update waits");
        return out.toByteArray();
    }
    private static byte[] mailUpgrade(byte[] bytes) {
        var input=new ClassReader(bytes);
        var out=new ClassWriter(input,0);
        var adapter=new ClassVisitor(Opcodes.ASM9,out) {
            int checks;
            @Override public MethodVisitor visitMethod(int flags,String method,String desc,String sig,String[] exceptions) {
                var visitor=super.visitMethod(flags,method,desc,sig,exceptions);
                if (!method.equals("convertMailList") || !desc.equals("()V")) return visitor;
                return new MethodVisitor(Opcodes.ASM9,visitor) {
                    @Override public void visitMethodInsn(int op,String owner,String method,String desc,boolean itf) {
                        if (op==Opcodes.INVOKEVIRTUAL && owner.equals(CONFIG) && method.equals("isList") &&
                                desc.equals("(Ljava/lang/String;)Z")) {
                            super.visitMethodInsn(op,owner,"get","(Ljava/lang/String;)Ljava/lang/Object;",false);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"dev/soil/runtime/EssentialsAccess",
                                    "legacyMail","(Ljava/lang/Object;)Z",false);
                            checks++;
                        } else super.visitMethodInsn(op,owner,method,desc,itf);
                    }
                };
            }
        };
        input.accept(adapter,0);
        if (adapter.checks!=1) throw new IllegalStateException("Unexpected EssentialsX mail migration");
        return out.toByteArray();
    }
    byte[] adapt(String name,byte[] bytes) {
        if (name.equals("com.earth2me.essentials.EssentialsUpgrade")) return mailUpgrade(bytes);
        if (name.equals("com.earth2me.essentials.updatecheck.UpdateChecker")) return updateWait(bytes);
        if (!legacyProviders || !name.equals(MAIN)) return bytes;
        var input=new ClassReader(bytes);
        var out=new ClassWriter(input,0);
        var adapter=new ClassVisitor(Opcodes.ASM9,out) {
            int state,aliases;
            @Override public MethodVisitor visitMethod(int flags,String method,String desc,String sig,String[] exceptions) {
                var visitor=super.visitMethod(flags,method,desc,sig,exceptions);
                if (!method.equals("onEnable") || !desc.equals("()V")) return visitor;
                return new MethodVisitor(Opcodes.ASM9,visitor) {
                    @Override public void visitTypeInsn(int op,String type) {
                        if (op==Opcodes.NEW && type.equals(REFLECTIVE_STATE)) type=API_STATE;
                        super.visitTypeInsn(op,type);
                    }
                    @Override public void visitMethodInsn(int op,String owner,String method,String desc,boolean itf) {
                        if (op==Opcodes.INVOKESPECIAL && method.equals("<init>")) {
                            if (owner.equals(REFLECTIVE_STATE) && desc.equals("()V")) {
                                owner=API_STATE;
                                state++;
                            } else if (owner.equals(ALIASES) && desc.equals("(Z)V")) {
                                // This flag selects the buildCommand overload with a sender.
                                super.visitInsn(Opcodes.POP);
                                super.visitInsn(Opcodes.ICONST_1);
                                aliases++;
                            }
                        }
                        super.visitMethodInsn(op,owner,method,desc,itf);
                    }
                };
            }
        };
        input.accept(adapter,0);
        if (adapter.state!=1 || adapter.aliases!=1) throw new IllegalStateException("Unexpected EssentialsX API calls");
        return out.toByteArray();
    }
}

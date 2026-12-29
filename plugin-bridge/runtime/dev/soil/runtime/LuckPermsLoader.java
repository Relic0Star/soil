package dev.soil.runtime;

import java.io.*;
import java.net.*;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.*;
import org.objectweb.asm.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * The pinned Bukkit release loads its implementation from a private nested JAR.
 * Insert a URLClassLoader base for that loader, preserving its own lookup order,
 * classpath, code source and resources. No JAR on disk is patched.
 */
public class LuckPermsLoader extends URLClassLoader {
    static { registerAsParallelCapable(); }
    private static final String SHA="57c1607207fce73c420e43d724606f4611369a409ac10430488ed93bffb08471";
    private static final String ROOT="me/lucko/luckperms/";
    private static final String NESTED=ROOT+"common/loader/JarInJarClassLoader";
    private static final String HTTP=ROOT+"common/http/AbstractHttpClient";
    private static final String REPOSITORY=ROOT+"common/locale/TranslationRepository";
    private static final String OK=ROOT+"lib/okhttp3/";
    private static final String LOADER=Type.getInternalName(LuckPermsLoader.class);
    private static final String JOB=Type.getInternalName(LuckPermsDownloads.class);
    private static final String BASE="java/net/URLClassLoader";
    private final LuckPermsDownloads downloads;

    static LuckPermsDownloads enable(Descriptor plugin,Path data) throws Exception {
        if (!plugin.key().equals("luckperms") || !plugin.meta().getVersion().equals("5.5.103") ||
                !plugin.meta().getMain().equals("me.lucko.luckperms.bukkit.loader.BukkitLoaderPlugin") ||
                Boolean.getBoolean("soil.plugins.disableLuckPermsTranslationsAdapter") ||
                !SHA.equals(PluginLibraries.sha(plugin.jar()))) return null;
        return new LuckPermsDownloads(data.resolve("translations/repository"));
    }

    protected LuckPermsLoader(URL[] urls,ClassLoader parent) {
        super(urls,parent);
        downloads=Objects.requireNonNull(((ExtensionLoader)parent).translations);
    }

    public static Runnable wrap(Runnable job,Object repository) {
        return ((LuckPermsLoader)repository.getClass().getClassLoader()).downloads.wrap(job);
    }

    public static void submit(Runnable enqueue,Object repository) {
        ((LuckPermsLoader)repository.getClass().getClassLoader()).downloads.submit(enqueue);
    }

    @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
        String internal=name.replace('.','/');
        if (!internal.equals(REPOSITORY) && !internal.equals(HTTP)) return super.findClass(name);
        URL resource=findResource(internal+".class");
        if (resource==null) throw new ClassNotFoundException(name);
        try {
            var connection=(JarURLConnection)resource.openConnection();
            connection.setUseCaches(false);
            var source=connection.getJarFileURL();
            try (var jar=connection.getJarFile()) {
                var entry=jar.getJarEntry(internal+".class");
                byte[] bytes;
                try (var in=jar.getInputStream(entry)) { bytes=in.readAllBytes(); }
                if (entry.getCodeSigners()!=null || !source.equals(getURLs()[0]))
                    throw new ClassNotFoundException("Unexpected nested dependency: "+name);
                String pkg=name.substring(0,name.lastIndexOf('.'));
                synchronized(this) {
                    if (getDefinedPackage(pkg)==null) {
                        var manifest=jar.getManifest();
                        if (manifest!=null) definePackage(pkg,manifest,source);
                        else definePackage(pkg,null,null,null,null,null,null,null);
                    }
                    var defined=getDefinedPackage(pkg);
                    if (defined.isSealed() && !defined.isSealed(source)) throw new SecurityException("Sealed package "+pkg);
                }
                byte[] adapted=adapt(internal,bytes);
                return defineClass(name,adapted,0,adapted.length,new CodeSource(source,entry.getCodeSigners()));
            }
        } catch(IOException e) { throw new ClassNotFoundException(name,e); }
    }

    static byte[] adaptLoader(String name,byte[] bytes) {
        return name.replace('.','/').equals(NESTED) ? adapt(NESTED,bytes) : bytes;
    }

    // All insertions preserve the original operand stack at each branch target.
    private static byte[] adapt(String type,byte[] bytes) {
        var reader=new ClassReader(bytes);
        if (!reader.getClassName().equals(type)) throw new IllegalArgumentException("Unexpected LuckPerms class");
        var output=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        var changes=new HashSet<String>();
        reader.accept(new ClassVisitor(ASM9,output) {
            @Override public void visit(int version,int access,String name,String signature,String parent,String[] interfaces) {
                if (type.equals(NESTED) && BASE.equals(parent)) parent=LOADER;
                super.visit(version,access,name,signature,parent,interfaces);
            }
            @Override public MethodVisitor visitMethod(int access,String method,String desc,String sig,String[] exceptions) {
                var visitor=super.visitMethod(access,method,desc,sig,exceptions);
                return new MethodVisitor(ASM9,visitor) {
                    @Override public void visitMethodInsn(int op,String owner,String name,String descriptor,boolean itf) {
                        if (type.equals(NESTED) && op==INVOKESPECIAL && owner.equals(BASE)) {
                            changes.add(name);
                            owner=LOADER;
                        } else if (type.equals(REPOSITORY)) {
                            if (method.equals("scheduleRefresh") && name.equals("executeAsync") &&
                                    owner.equals(ROOT+"common/plugin/scheduler/SchedulerAdapter")) {
                                changes.add(name);
                                super.visitVarInsn(ALOAD,0);
                                super.visitMethodInsn(INVOKESTATIC,LOADER,"wrap",
                                        "(Ljava/lang/Runnable;Ljava/lang/Object;)Ljava/lang/Runnable;",false);
                                // Capture scheduler.executeAsync(wrappedJob) without linking Soil against LP.
                                super.visitInvokeDynamicInsn("run","(L"+owner+";Ljava/lang/Runnable;)Ljava/lang/Runnable;",
                                        METAFACTORY,Type.getMethodType("()V"),
                                        new Handle(H_INVOKEINTERFACE,owner,name,descriptor,true),Type.getMethodType("()V"));
                                super.visitVarInsn(ALOAD,0);
                                super.visitMethodInsn(INVOKESTATIC,LOADER,"submit",
                                        "(Ljava/lang/Runnable;Ljava/lang/Object;)V",false);
                                return;
                            } else if (method.equals("downloadAndInstallTranslations")) {
                                if (owner.equals(REPOSITORY) && name.equals("clearDirectory")) {
                                    changes.add(name);
                                    super.visitVarInsn(ALOAD,1);
                                    super.visitMethodInsn(INVOKESTATIC,JOB,"defer",
                                            "(Ljava/util/function/Predicate;Ljava/util/List;)Ljava/util/function/Predicate;",false);
                                } else if (owner.equals("java/nio/file/Files") && name.equals("copy")) {
                                    changes.add(name);
                                    owner=JOB;
                                } else if (owner.equals(REPOSITORY) && name.equals("writeLastRefreshTime")) {
                                    changes.add(name);
                                    super.visitMethodInsn(INVOKESTATIC,JOB,"publish","()V",false);
                                }
                            }
                        }
                        super.visitMethodInsn(op,owner,name,descriptor,itf);
                        if (type.equals(HTTP) && method.equals("makeHttpRequest") &&
                                owner.equals(OK+"OkHttpClient") && name.equals("newCall")) {
                            changes.add(name);
                            // The cancellation handle remains valid while the response body is read.
                            super.visitInsn(DUP);
                            super.visitInvokeDynamicInsn("run","(L"+OK+"Call;)Ljava/lang/Runnable;",
                                    METAFACTORY,Type.getMethodType("()V"),
                                    new Handle(H_INVOKEINTERFACE,OK+"Call","cancel","()V",true),Type.getMethodType("()V"));
                            super.visitMethodInsn(INVOKESTATIC,JOB,"track","(Ljava/lang/Runnable;)V",false);
                        }
                    }
                };
            }
        },0);
        var expected=switch(type) {
            case NESTED -> Set.of("<init>","loadClass");
            case HTTP -> Set.of("newCall");
            case REPOSITORY -> Set.of("executeAsync","clearDirectory","copy","writeLastRefreshTime");
            default -> throw new AssertionError(type);
        };
        if (!changes.equals(expected)) throw new IllegalStateException("Unrecognized LuckPerms calls in "+type);
        return output.toByteArray();
    }
    private static final Handle METAFACTORY=new Handle(H_INVOKESTATIC,"java/lang/invoke/LambdaMetafactory","metafactory",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"+
            "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",false);
}

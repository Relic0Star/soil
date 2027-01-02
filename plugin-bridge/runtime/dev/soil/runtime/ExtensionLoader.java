package dev.soil.runtime;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;
import java.util.jar.*;
import java.security.CodeSource;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipFile;
import org.bukkit.Server;
import org.bukkit.plugin.java.JavaPlugin;
import io.papermc.paper.plugin.bootstrap.*;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.*;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

/** One namespace per plugin. Never fall through into unrelated plugins. */
final class ExtensionLoader extends URLClassLoader implements ConfiguredPluginClassLoader {
    static { registerAsParallelCapable(); }
    final Descriptor description;
    private final Path data;
    private final JarFile jar;
    private final boolean observePools;
    private final boolean worldEdit;
    private final boolean cmi;
    private volatile boolean cmiBinding;
    private volatile Class<?> cmiDisplay,cmiKits,cmiVersion;
    final EssentialsAccess essentials;
    final LuckPermsDownloads translations;
    private static final String ADAPTER_DIR="/META-INF/soil-adapters/worldedit/";
    final PluginExecutors executors=new PluginExecutors();
    private final Server server;
    private final Scheduler scheduler;
    private final Logger logger;
    private final List<String> importNames;
    private volatile List<ExtensionLoader> imports=List.of();
    private JavaPlugin plugin;
    private boolean initializing;
    private final PluginClassLoaderGroup group=new PluginClassLoaderGroup() {
        public Class<?> getClassByName(String name,boolean resolve, ConfiguredPluginClassLoader requester) {
            if (requester!=ExtensionLoader.this) return null;
            String entry=name.replace('.','/')+".class";
            for (var dep:imports) {
                // The provider's URLs may include private libraries. Never
                // re-export those or a class the JVM resolved on its behalf.
                if (dep.jar.getJarEntry(entry)==null) continue;
                try {
                    var type=dep.loadClass(name,resolve,false,false);
                    if (type.getClassLoader()==dep) return type;
                } catch (ClassNotFoundException ignored) {}
            }
            return null;
        }
        public synchronized void remove(ConfiguredPluginClassLoader cl) {
            if (!imports.contains(cl)) return;
            var remaining=new HashMap<String,ExtensionLoader>();
            for (var dep:imports) if (dep!=cl) {
                remaining.put(dep.description.key(),dep);
                for (var alias:dep.description.aliases()) remaining.put(alias,dep);
            }
            link(remaining);
        }
        public void add(ConfiguredPluginClassLoader cl) { throw new UnsupportedOperationException("Static dependency graph"); }
        public ClassLoaderAccess getAccess() { return cl -> cl==ExtensionLoader.this || imports.contains(cl); }
    };
    ExtensionLoader(Descriptor description, GameApi game, Path data) throws Exception {
        super(PluginLibraries.classPath(description),ExtensionLoader.class.getClassLoader());
        this.description=description;
        this.importNames=description.imports().stream().sorted().toList();
        this.server=game.server;
        this.scheduler=game.runtime.scheduler;
        this.cmi=CmiAccess.enable(description,game);
        this.essentials=EssentialsAccess.enable(description);
        this.translations=LuckPermsLoader.enable(description,data);
        this.data=data;
        this.logger=Logger.getLogger("Soil." + description.name());
        worldEdit=description.name().equals("WorldEdit") &&
                "dev.soil.worldedit.SoilAdapter".equals(System.getProperty("worldedit.bukkit.adapter")) &&
                matchesWorldEdit(description.jar());
        jar=new JarFile(description.jar().toFile(),true,ZipFile.OPEN_READ,JarFile.runtimeVersion());
        observePools=!Boolean.getBoolean("soil.plugins.unmanagedExecutors") &&
                jar.stream().noneMatch(e->e.getName().toUpperCase(Locale.ROOT).matches("META-INF/[^/]+[.](RSA|DSA|EC|SF)"));
    }
    private boolean matchesWorldEdit(Path file) throws Exception {
        var hash=java.security.MessageDigest.getInstance("SHA-256");
        try (var stream=new java.security.DigestInputStream(Files.newInputStream(file),hash)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        try (var in=ExtensionLoader.class.getResourceAsStream(ADAPTER_DIR+"plugin.sha256")) {
            if (in!=null && new String(in.readAllBytes(),StandardCharsets.US_ASCII).equals(HexFormat.of().formatHex(hash.digest())))
                return true;
        }
        logger.warning("Unrecognized WorldEdit JAR. The optional Soil adapter is unavailable for this build.");
        return false;
    }
    private Class<?> adapter(String name,boolean resolve) throws ClassNotFoundException {
        if (!worldEdit || !name.matches("dev[.]soil[.]worldedit[.]SoilAdapter([$][A-Za-z0-9_]+)*"))
            throw new ClassNotFoundException(name);
        synchronized(getClassLoadingLock(name)) {
            var result=findLoadedClass(name);
            if (result==null) {
                var resource=ADAPTER_DIR+name.replace('.','/')+".class";
                try (var in=ExtensionLoader.class.getResourceAsStream(resource)) {
                    if (in==null) throw new ClassNotFoundException(name);
                    byte[] bytes=in.readAllBytes();
                    result=defineClass(name,bytes,0,bytes.length);
                } catch(IOException failed) { throw new ClassNotFoundException(name,failed); }
            }
            if (resolve) resolveClass(result);
            return result;
        }
    }
    void link(Map<String,ExtensionLoader> found) {
        // Read descriptors directly: other loaders may not have linked yet.
        // Breadth first keeps direct providers ahead of transitive ones.
        var seen=new LinkedHashSet<ExtensionLoader>();
        var queue=new ArrayDeque<ExtensionLoader>();
        seen.add(this);
        queue.add(this);
        while (!queue.isEmpty()) {
            var from=queue.remove();
            for (String name:from.importNames) {
                var dep=found.get(name);
                if (dep!=null && seen.add(dep)) queue.add(dep);
            }
        }
        seen.remove(this);
        imports=List.copyOf(seen);
    }
    @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
        boolean binding=CmiNms.target(name) && imports.stream().anyMatch(dep->dep.cmi &&
                "1.5.9.9".equals(dep.description.meta().getVersion()));
        if (!observePools && !cmi && !binding && essentials==null && translations==null) return super.findClass(name);
        var entry=jar.getJarEntry(name.replace('.','/')+".class");
        if (entry==null || entry.getSize()>8_388_608) return super.findClass(name);
        try {
            byte[] bytes;
            try (var in=jar.getInputStream(entry)) { bytes=in.readAllBytes(); }
            String content=new String(bytes,StandardCharsets.ISO_8859_1);
            if (entry.getCodeSigners()!=null) return super.findClass(name);
            byte[] observed=binding ? CmiNms.adapt(description,name,bytes) :
                    cmi ? CmiAccess.adapt(bytes,"1.5.9.9".equals(description.meta().getVersion())) :
                    essentials!=null ? essentials.adapt(name,bytes) :
                    translations!=null ? LuckPermsLoader.adaptLoader(name,bytes) : bytes;
            boolean mapped=binding && observed!=bytes;
            if (observePools && (content.contains("java/util/concurrent/Executors") || content.contains("java/util/Timer")))
                observed=PluginExecutors.observe(observed);
            // Remember the exact original command class. Its lookup and version checks stay intact.
            boolean version=binding && observed==bytes && CmiNms.verifiedVersion(description,name,bytes);
            if (bytes==observed && !version) return super.findClass(name);
            var location=description.jar().toUri().toURL();
            int split=name.lastIndexOf('.');
            if (split>0) {
                String pkg=name.substring(0,split);
                var manifest=jar.getManifest();
                synchronized(this) {
                    if (getDefinedPackage(pkg)==null) {
                        if (manifest==null) definePackage(pkg,null,null,null,null,null,null,null);
                        else definePackage(pkg,manifest,location);
                    }
                    var defined=getDefinedPackage(pkg);
                    if (defined.isSealed() && !defined.isSealed(location)) throw new SecurityException("Sealed package "+pkg);
                }
            }
            var result=defineClass(name,observed,0,observed.length,new CodeSource(location,entry.getCodeSigners()));
            if (version) cmiVersion=result;
            if (mapped && CmiNms.DISPLAY.equals(name)) cmiDisplay=result;
            if (mapped && CmiNms.KITS.equals(name)) cmiKits=result;
            if (mapped && CmiNms.BINDING.equals(name)) {
                cmiBinding=true;
                PluginAccess.LOG.info("CMI 9.7.6.5 verified NBT binding active for Forge 1.20.1");
            }
            return result;
        } catch (IOException e) { throw new ClassNotFoundException(name,e); }
    }
    @Override public void close() throws IOException {
        if (translations!=null) translations.stop();
        executors.stop();
        try { jar.close(); } finally { super.close(); }
    }
    @Override public URL getResource(String name) {
        URL own=findResource(name);
        return own!=null ? own : super.getResource(name);
    }
    @Override public Enumeration<URL> getResources(String name) throws IOException {
        if (name.startsWith("META-INF/services/")) return super.getResources(name);
        return findResources(name);
    }
    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        return loadClass(name,resolve,true,true);
    }
    @Override public Class<?> loadClass(String name, boolean resolve, boolean checkGlobal, boolean checkLibraries)
            throws ClassNotFoundException {
        if (name.startsWith("dev.soil.worldedit.")) return adapter(name,resolve);
        if (name.startsWith("org.bukkit.") || name.startsWith("io.papermc.") || name.startsWith("java.") ||
            name.startsWith("dev.soil.") || name.startsWith("net.minecraft.") ||
            name.startsWith("net.md_5.bungee.api.chat.") || name.startsWith("com.destroystokyo.paper."))
            return getParent().loadClass(name);
        try {
            if (!checkLibraries && jar.getJarEntry(name.replace('.','/')+".class")==null) {
                if (!checkGlobal) throw new ClassNotFoundException(name);
                return getParent().loadClass(name);
            }
            var type=super.loadClass(name,resolve);
            if (checkGlobal || type.getClassLoader()==this) return type;
            throw new ClassNotFoundException(name);
        } catch (ClassNotFoundException original) {
            if (checkGlobal) {
                Class<?> shared=group.getClassByName(name,resolve,this);
                if (shared!=null) return shared;
                if (cmi && CmiNms.shared(name)) {
                    var provider=server.getPluginManager().getPlugin("CMI");
                    if (provider!=null && provider.isEnabled() && provider.getClass().getClassLoader() instanceof ExtensionLoader loader &&
                            loader.cmiBinding && loader.imports.contains(this))
                        return loader.loadClass(name,resolve,false,false);
                }
                // Legacy Bukkit service consumers often discover providers at runtime,
                // before declaring an optional dependency. Never expose their implementation classes.
                if (!description.paper()) {
                    for (var service:server.getServicesManager().getKnownServices()) {
                        if (service.getName().equals(name)) return service;
                    }
                    var vault=server.getPluginManager().getPlugin("Vault");
                    if (vault!=null && vault.isEnabled() && vault.getClass().getClassLoader()!=this &&
                            name.matches("net[.]milkbowl[.]vault[.](permission|economy|chat)[.](Permission|Economy|Chat|EconomyResponse)([$].*)?"))
                        return Class.forName(name,false,vault.getClass().getClassLoader());
                }
            }
            throw original;
        }
    }
    @Override public PluginClassLoaderGroup getGroup() { return group; }
    @Override public PluginMeta getConfiguration() { return description.meta(); }
    @Override public JavaPlugin getPlugin() { return plugin; }
    boolean verifiedCmiGui(Class<?> caller) {
        return cmi && caller==findLoadedClass("net.Zrips.CMILib.GUI.GUIListener");
    }
    boolean verifiedCmiDisplay(Class<?> caller) { return cmiBinding && caller==cmiDisplay; }
    boolean verifiedCmiKits(Class<?> caller) { return cmiBinding && caller==cmiKits; }
    boolean verifiedVersionReturn(List<StackWalker.StackFrame> callers) {
        if (!cmiBinding || callers.size()!=3 || callers.get(2).getDeclaringClass()!=cmiVersion ||
                !callers.get(2).getMethodName().equals("lambda$0")) return false;
        var impl=callers.get(0).getDeclaringClass();
        return impl.getClassLoader() instanceof ExtensionLoader lib && lib.cmi && imports.contains(lib) &&
                "1.5.9.9".equals(lib.description.meta().getVersion()) &&
                impl==lib.findLoadedClass("net.Zrips.CMILib.Version.Schedulers.CMIBukkitImpl") &&
                callers.get(1).getDeclaringClass()==lib.findLoadedClass("net.Zrips.CMILib.Version.Schedulers.CMIScheduler") &&
                callers.get(0).getMethodName().equals("runTask") && callers.get(1).getMethodName().equals("runTask");
    }
    boolean cmiEconomyReady() throws ReflectiveOperationException {
        if (!cmiBinding || !plugin.isEnabled()) return false;
        var manager=plugin.getClass().getMethod("getEconomyManager").invoke(plugin);
        return manager!=null && Boolean.TRUE.equals(manager.getClass().getMethod("isEnabled").invoke(manager));
    }
    @Override public void init(JavaPlugin value) {
        if (!initializing || plugin!=null || value.getClass().getClassLoader()!=this)
            throw new IllegalStateException("Plugin main initialized twice or outside its loader");
        plugin=value;
        value.init(server,description.meta(),data.toFile(),description.jar().toFile(),this,getConfiguration(),logger);
        scheduler.loading(value);
    }
    private Class<?> local(String name) throws ClassNotFoundException {
        var main=Class.forName(name,false,this);
        if (main.getClassLoader()!=this) throw new ClassNotFoundException("Entry is outside this plugin: "+name);
        return main;
    }
    JavaPlugin create() throws Exception {
        var context = new BootstrapContext() {
            public PluginMeta getConfiguration() { return description.meta(); }
            public Path getDataDirectory() { return data; }
            public ComponentLogger getLogger() { return ComponentLogger.logger(description.name()); }
            public Path getPluginSource() { return description.jar(); }
        };
        PluginBootstrap bootstrap=null;
        if (description.bootstrap()!=null) {
            bootstrap=local(description.bootstrap()).asSubclass(PluginBootstrap.class).getConstructor().newInstance();
            bootstrap.bootstrap(context);
        }
        initializing=true;
        try {
            var result=bootstrap==null ? local(description.meta().getMain()).asSubclass(JavaPlugin.class)
                    .getConstructor().newInstance() : bootstrap.createPlugin(context);
            if (result==null || result!=plugin) throw new IllegalStateException("Invalid JavaPlugin constructor");
            return result;
        } finally { initializing=false; }
    }
}

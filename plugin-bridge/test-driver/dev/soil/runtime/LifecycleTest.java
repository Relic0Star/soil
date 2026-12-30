package dev.soil.runtime;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.jar.*;
import org.bukkit.Bukkit;

/** Failures in one descriptor, dependency or executor must not poison the next plugin. */
final class LifecycleTest {
    private static String descriptor(String name,String extra) {
        return "name: "+name+"\nversion: '1.0'\napi-version: '1.20'\nmain: example.Entry\n"+extra;
    }
    private static Path jar(Path dir,String file,boolean paper,String text) throws Exception {
        Path target=dir.resolve(file+".jar");
        try (var stream=new JarOutputStream(Files.newOutputStream(target,StandardOpenOption.CREATE_NEW))) {
            stream.putNextEntry(new JarEntry(paper ? "paper-plugin.yml" : "plugin.yml"));
            stream.write(text.getBytes(StandardCharsets.UTF_8));
            stream.closeEntry();
        }
        return target;
    }
    private static void optionalOrder(BridgeTest h,Path root) throws Exception {
        var dir=Files.createDirectory(root.resolve("optional-order"));
        jar(dir,"chat",false,descriptor("AChat","softdepend: [Money]\n"));
        jar(dir,"board",false,descriptor("ABoard","provides: [BoardApi]\n"));
        jar(dir,"format",false,descriptor("Formatter","depend: [Money]\n"));
        jar(dir,"tab",false,descriptor("ATab","softdepend: [Formatter]\n"));
        jar(dir,"provider",false,descriptor("Economy","provides: [Money]\nsoftdepend: [Permissions]\nloadbefore: [BoardApi]\n"));
        jar(dir,"permissions",false,descriptor("Permissions","softdepend: [Economy]\n"));
        var errors=new TreeMap<String,String>();
        var order=PluginGraph.resolve(dir,errors::put).stream().map(Descriptor::name).toList();
        h.require(errors.isEmpty() && order.size()==6,"optional cycle keeps all providers");
        h.require(order.indexOf("Economy")<order.indexOf("AChat") && order.indexOf("Economy")<order.indexOf("ABoard"),
                "cycle does not discard unrelated softdepend or loadbefore aliases");
        h.require(order.indexOf("Economy")<order.indexOf("Formatter") && order.indexOf("Formatter")<order.indexOf("ATab"),
                "cycle preserves hard and optional dependency chain");
        h.require(order.equals(PluginGraph.resolve(dir,errors::put).stream().map(Descriptor::name).toList()),
                "stable order around optional cycle");

        var blocked=Files.createDirectory(root.resolve("blocked-order"));
        jar(blocked,"loop1",false,descriptor("LoopA","depend: [LoopB]\nprovides: [Unavailable]\nsoftdepend: [AConsumer]\n"));
        jar(blocked,"loop2",false,descriptor("LoopB","depend: [LoopA]\n"));
        jar(blocked,"required",false,descriptor("Required","depend: [Unavailable]\n"));
        jar(blocked,"consumer",false,descriptor("AConsumer","softdepend: [Provider]\n"));
        jar(blocked,"provider",false,descriptor("Provider","softdepend: [Unavailable]\n"));
        jar(blocked,"paper",true,descriptor("PaperClient","dependencies:\n  server:\n    Required:\n      load: AFTER\n"));
        var kept=PluginGraph.resolve(blocked,errors::put).stream().map(Descriptor::name).toList();
        h.require(kept.equals(List.of("Provider","AConsumer")),"optional provider survives a hard cycle in dependency order");
        h.require(errors.keySet().equals(Set.of("LoopA","LoopB","Required","PaperClient")),
                "hard cycle rejects transitive and reverse-order Paper requirements");
    }
    private static boolean hidden(ClassLoader loader,String name) {
        try { loader.loadClass(name);return false; }
        catch(ClassNotFoundException expected) { return true; }
    }
    // Isolate the dependency that may never start when pending tasks are cancelled.
    // These are the two CompletableFuture waits in the release and dev update paths.
    public static final class UpdateLookup implements java.util.function.BiFunction<CompletableFuture<String>,Boolean,String> {
        public String apply(CompletableFuture<String> future,Boolean dev) {
            return getVersionMessages(future,dev);
        }
        String getVersionMessages(CompletableFuture<String> future,boolean dev) {
            if (dev) return future.join();
            return future.join();
        }
    }
    @SuppressWarnings("unchecked")
    private static void checkUpdateShutdown(BridgeTest h,org.bukkit.plugin.Plugin owner) throws Exception {
        var constructor=EssentialsAccess.class.getDeclaredConstructor(boolean.class);
        constructor.setAccessible(true);
        byte[] bytes;
        try (var in=UpdateLookup.class.getResourceAsStream("LifecycleTest$UpdateLookup.class")) {
            bytes=constructor.newInstance(false).adapt("com.earth2me.essentials.updatecheck.UpdateChecker",in.readAllBytes());
        }
        var type=new ClassLoader(LifecycleTest.class.getClassLoader()) {
            Class<?> rewritten() { return defineClass(null,bytes,0,bytes.length); }
        }.rewritten();
        var lookup=(java.util.function.BiFunction<CompletableFuture<String>,Boolean,String>)type.getConstructor().newInstance();
        h.require("current".equals(lookup.apply(CompletableFuture.completedFuture("current"),false)),"update response preserved");
        var cause=new IOException("network error");
        try {
            lookup.apply(CompletableFuture.failedFuture(cause),true);
            throw new AssertionError("failed update treated as success");
        } catch (CompletionException e) { h.require(e.getCause()==cause,"preserve update failure"); }
        var pending=new CompletableFuture<String>();
        var started=new CountDownLatch(1);
        var released=new CountDownLatch(1);
        var problems=new ConcurrentLinkedQueue<String>();
        var logger=new java.util.logging.Handler() {
            public void publish(java.util.logging.LogRecord record) {
                if (record.getLevel().intValue()>=java.util.logging.Level.WARNING.intValue()) problems.add(record.getMessage());
            }
            public void flush() {}
            public void close() {}
        };
        var scheduler=new Scheduler();
        PluginAccess.LOG.addHandler(logger);
        try {
            scheduler.enable(owner);
            scheduler.runTaskAsynchronously(owner,()->{
                started.countDown();
                try { lookup.apply(pending,false); }
                finally { released.countDown(); }
            });
            scheduler.heartbeat();
            h.require(started.await(5,TimeUnit.SECONDS),"version check started");
            scheduler.disable(owner);
            scheduler.close();
            h.require(released.getCount()==0 && scheduler.getActiveWorkers().isEmpty(),"no version wait left on shutdown");
            h.require(!pending.isDone() && problems.isEmpty(),"shutdown did not fabricate an update or log an error "+problems);
        } finally {
            PluginAccess.LOG.removeHandler(logger);
            pending.complete("cleanup");
            scheduler.close();
        }
    }
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]),root=Files.createTempDirectory(out,"lifecycle-");
        var h=new BridgeTest(root);
        h.require("<Nick> 100% & ok".equals(ChatEvents.format("<%1$s> 100%% %2$s","Nick","& ok")),"chat format");
        h.require(ChatEvents.format("%999999999s %s","Nick","body")==null,"reject width");
        h.require(EssentialsAccess.legacyMail(List.of("old","second")),"migrate text mail");
        h.require(!EssentialsAccess.legacyMail(List.of(Map.of("message","new"))),"preserve structured mail");
        h.require(!EssentialsAccess.legacyMail(List.of("old",Map.of("message","new"))),"no lossy mixed conversion");
        h.require(!EssentialsAccess.legacyMail(List.of()) && !EssentialsAccess.legacyMail(null) &&
                !EssentialsAccess.legacyMail("scalar"),"not a mailbox");
        h.require(ChatEvents.format("%1$s","Nick","body")==null,"missing body");
        h.require(ChatEvents.format("%2$s %2$s","Nick","body")==null,"repeated body");
        var dir=Files.createDirectory(root.resolve("graph"));
        jar(dir,"broken",false,"name: MissingFields\n");
        jar(dir,"dupkey",false,descriptor("First","name: Second\n"));
        jar(dir,"deep",false,descriptor("TooLarge","#"+"x".repeat(1_048_576)));
        jar(dir,"reserved",false,descriptor("CON.config",""));
        jar(dir,"traversal",false,descriptor("../outside",""));
        jar(dir,"loader",true,descriptor("CustomLoader","loader: example.Loader\n"));
        jar(dir,"external",false,descriptor("Libraries","libraries: [example:lib:1.0]\n"));
        jar(dir,"newer",true,descriptor("Newer","").replace("'1.20'","'1.21'"));
        jar(dir,"collision-a",false,descriptor("ProviderA","provides: [Shared]\n"));
        jar(dir,"collision-b",false,descriptor("SHARED",""));
        jar(dir,"missing",false,descriptor("Missing","depend: [ProviderA]\n"));
        jar(dir,"consumer",false,descriptor("Consumer","depend: [Missing]\n"));
        jar(dir,"self",false,descriptor("Self","depend: [Self]\n"));
        jar(dir,"cycle-a",false,descriptor("CycleA","depend: [CycleB]\n"));
        jar(dir,"cycle-b",false,descriptor("CycleB","depend: [CycleA]\n"));
        jar(dir,"early",false,descriptor("TooEarly","load: STARTUP\ndepend: [Provider]\n"));
        jar(dir,"alias",false,descriptor("Provider","provides: [Alias]\n"));
        jar(dir,"uses",false,descriptor("ApiClient","depend: [Alias]\n"));
        jar(dir,"first",false,descriptor("Init","load: STARTUP\n"));
        jar(dir,"soft-a",false,descriptor("SoftA","softdepend: [SoftB]\n"));
        jar(dir,"soft-b",false,descriptor("SoftB","softdepend: [SoftA]\n"));
        jar(dir,"after",true,descriptor("WithAfter","dependencies:\n  server:\n    Provider:\n      load: AFTER\n"));
        var errors=new TreeMap<String,String>();
        var found=PluginGraph.resolve(dir,errors::put);
        var names=found.stream().map(Descriptor::name).toList();
        h.require(new HashSet<>(names).equals(Set.of("Provider","ApiClient","Init","SoftA","SoftB","WithAfter")),"graph "+names);
        h.require(errors.size()==16,"graph rejections "+errors.keySet());
        h.require(names.get(0).equals("Init") && names.indexOf("WithAfter")<names.indexOf("Provider") &&
                names.indexOf("Provider")<names.indexOf("ApiClient"),"order and alias");
        h.require(names.equals(PluginGraph.resolve(dir,(a,b)->{}).stream().map(Descriptor::name).toList()),"stable order");
        h.require(!Files.exists(root.resolve("outside")),"descriptor cannot create directories");
        optionalOrder(h,root);
        Path custom=root.resolve("nodes.txt");
        for (String invalid:List.of("Plugin a.*","Plugin soil.plugins","Plugin bukkit.foo","Plugin a.b\nplugin a.b",
                "Plugin a.b more","no-node","Plugin soilplugins.bukkit.test")) {
            Files.writeString(custom,invalid);
            try { PermissionExports.read(custom);throw new AssertionError("bad export allowed"); }
            catch (IOException expected) { h.require(expected.getMessage().contains("permission"),"invalid export"); }
        }
        Path login=Files.createDirectory(root.resolve("login"));
        var provider=jar(login,"renamed",false,descriptor("AuthMe","libraries: [example:lib:1.0]\n"));
        jar(login,"duplicate",false,descriptor("Other","provides: [AuthMe]\n"));
        var detected=new java.util.concurrent.atomic.AtomicInteger();
        var selected=PluginGraph.resolve(login,(a,b)->{},detected::incrementAndGet);
        h.require(selected.isEmpty() && detected.get()==1,"conflict cannot remove login requirement");
        try {
            PluginLibraries.classPath(Descriptor.read(provider));
            throw new AssertionError("untrusted dependency provider");
        } catch (java.io.IOException expected) {
            h.require(expected.getMessage().contains("Unrecognized AuthMe JAR"),"do not resolve arbitrary libraries");
        }
        Files.writeString(login.resolve("AuthMe-5.7.0.jar"),"incomplete");
        PluginGraph.resolve(login,(a,b)->{},detected::incrementAndGet);
        h.require(detected.get()==3,"damaged AuthMe provider requires login");
        Path plugins=Files.createDirectory(root.resolve("plugins"));
        for(String kind:List.of("bukkit","bootstrap","spigot","paper"))
            Files.copy(out.resolve("test-"+kind+".jar"),plugins.resolve(kind+".jar"));
        var b=new PluginRuntime();
        try {
            b.start(h);
            var boot=b.getPlugin("SoilBootstrap");
            h.require(boot!=null && !boot.isEnabled(),"post-world plugin waits for ready");
            b.ready();
            var welcome=b.getPlugin("SoilWelcome");
            var spigot=b.getPlugin("SoilSpigot");
            var paper=b.getPlugin("SoilPaper");
            h.require(boot.isEnabled() && welcome.isEnabled() && spigot.isEnabled() && paper.isEnabled(),"successfully bootstrapped");
            checkUpdateShutdown(h,welcome);
            var worker=(ExecutorService)boot.getClass().getMethod("worker").invoke(boot);
            h.require(!worker.isShutdown(),"executor alive");
            var noImports=boot.getClass().getClassLoader();
            var shared=paper.getClass().getClassLoader();
            h.require(hidden(noImports,welcome.getClass().getName()),"join-classpath false");
            h.require(hidden(noImports,"dev.soil.worldedit.SoilAdapter"),"optional adapter isolation");
            h.require(shared.loadClass(welcome.getClass().getName())==welcome.getClass(),"declared import");
            h.require(hidden(shared,boot.getClass().getName()),"unrelated plugin isolation");
            h.require(shared.loadClass("org.bukkit.Bukkit")==Bukkit.class,"single API identity");
            LoaderLinksTest.run(h,b.api);
            var player=Bukkit.getPlayer(h.user);
            var world=player.getWorld();
            var block=world.getBlockAt(1,70,-5);
            var one=new org.bukkit.metadata.FixedMetadataValue(welcome,42);
            var two=new org.bukkit.metadata.FixedMetadataValue(paper,"other");
            player.setMetadata("example",one);
            player.setMetadata("example",two);
            player.setMetadata("example",two);
            h.require(player.getMetadata("example").size()==2,"one metadata value per owner");
            player.removeMetadata("example",paper);
            h.require(player.getMetadata("example").size()==1 && player.getMetadata("example").get(0).asInt()==42,"targeted metadata removal");
            world.setMetadata("example",two);
            block.setMetadata("example",one);
            h.require(world.getMetadata("example").get(0).asString().equals("other") &&
                    world.getBlockAt(1,70,-5).hasMetadata("example") && !world.getBlockAt(1,70,5).hasMetadata("example"),"world and block metadata identity");
            CompletableFuture.runAsync(()->player.setDisplayName("AsyncName")).get(3,TimeUnit.SECONDS);
            h.require(player.getDisplayName().equals("AsyncName"),"published chat display name");
            b.quit(h.user);
            h.require(!player.hasMetadata("example") && !Bukkit.getPlayer(h.user).hasMetadata("example"),"no metadata after reconnect");
            b.disablePlugin(welcome);
            h.require(!world.hasMetadata("example") && !block.hasMetadata("example"),"metadata retired on disable");
            h.require(!boot.isEnabled() && !spigot.isEnabled() && !paper.isEnabled() && !welcome.isEnabled(),"disable required dependents");
            h.require(worker.awaitTermination(3,TimeUnit.SECONDS),"plugin-owned pool reclaimed");
            h.require(!b.labels().contains("soilhello") && !b.labels().contains("soilspigot"),"commands detached");
        } finally { b.close(); }
        System.out.println("PASS "+h.checks+" descriptor, bootstrap and lifecycle checks");
    }
}

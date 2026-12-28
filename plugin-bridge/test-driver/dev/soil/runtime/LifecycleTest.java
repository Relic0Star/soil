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
    private static boolean hidden(ClassLoader loader,String name) {
        try { loader.loadClass(name);return false; }
        catch(ClassNotFoundException expected) { return true; }
    }
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]),root=Files.createTempDirectory(out,"lifecycle-");
        var h=new BridgeTest(root);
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
            var worker=(ExecutorService)boot.getClass().getMethod("worker").invoke(boot);
            h.require(!worker.isShutdown(),"executor alive");
            var noImports=boot.getClass().getClassLoader();
            var shared=paper.getClass().getClassLoader();
            h.require(hidden(noImports,welcome.getClass().getName()),"join-classpath false");
            h.require(hidden(noImports,"dev.soil.worldedit.SoilAdapter"),"optional adapter isolation");
            h.require(shared.loadClass(welcome.getClass().getName())==welcome.getClass(),"declared import");
            h.require(hidden(shared,boot.getClass().getName()),"unrelated plugin isolation");
            h.require(shared.loadClass("org.bukkit.Bukkit")==Bukkit.class,"single API identity");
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

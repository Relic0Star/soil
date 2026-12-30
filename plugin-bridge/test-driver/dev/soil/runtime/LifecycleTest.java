package dev.soil.runtime;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.jar.*;
import org.bukkit.Bukkit;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;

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

        var phases=Files.createDirectory(root.resolve("phase-order"));
        jar(phases,"first",false,descriptor("EarlyA","load: STARTUP\nsoftdepend: [EarlyB]\nprovides: [EarlyApi]\n"));
        jar(phases,"second",false,descriptor("EarlyB","load: STARTUP\nsoftdepend: [EarlyApi]\n"));
        jar(phases,"consumer",false,descriptor("AConsumer","load: STARTUP\ndepend: [EarlyB]\n"));
        jar(phases,"late",false,descriptor("Late",""));
        var phaseOrder=PluginGraph.resolve(phases,errors::put).stream().map(Descriptor::name).toList();
        h.require(errors.isEmpty() && phaseOrder.equals(List.of("EarlyA","EarlyB","AConsumer","Late")),
                "STARTUP soft cycle and its consumer precede ready POSTWORLD plugins "+phaseOrder);

        var hints=Files.createDirectory(root.resolve("loadbefore-hints"));
        jar(hints,"base",false,descriptor("Base","provides: [BaseApi]\n"));
        jar(hints,"direct",false,descriptor("Direct","depend: [Base]\nloadbefore: [Base]\n"));
        jar(hints,"alias",false,descriptor("Alias","depend: [Base]\nloadbefore: [BaseApi]\n"));
        var hintOrder=PluginGraph.resolve(hints,errors::put).stream().map(Descriptor::name).toList();
        h.require(errors.isEmpty() && hintOrder.equals(List.of("Base","Alias","Direct")),
                "required provider precedes contradictory loadbefore by name or alias "+hintOrder+" "+errors);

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

        // The Paper client asks to start before a provider. Its own failure
        // must not prevent that independent provider and its users from loading.
        errors.clear();
        var reverse=Files.createDirectory(root.resolve("reverse-cycle"));
        jar(reverse,"provider",false,descriptor("Provider","provides: [Api]\n"));
        jar(reverse,"consumer",false,descriptor("Consumer","depend: [Api]\n"));
        jar(reverse,"paper",true,descriptor("LoopA","dependencies:\n  server:\n    LoopB:\n      load: BEFORE\n    Api:\n      load: AFTER\n"));
        jar(reverse,"b",false,descriptor("LoopB","depend: [LoopA]\n"));
        jar(reverse,"blocked",false,descriptor("RequiresLoop","depend: [LoopB]\n"));
        var unaffected=PluginGraph.resolve(reverse,errors::put).stream().map(Descriptor::name).toList();
        h.require(unaffected.equals(List.of("Provider","Consumer")),"healthy provider ordered after rejected Paper cycle "+errors);
        h.require(errors.keySet().equals(Set.of("LoopA","LoopB","RequiresLoop")) &&
                errors.get("RequiresLoop").contains("loopb"),"propagate failure only across real dependencies");
    }
    private static void failedLoads(BridgeTest h,PluginRuntime runtime,Path plugins) throws Exception {
        for (String phase:List.of("Constructor","Bootstrap")) {
            var path=Files.copy(plugins.resolve("bootstrap.jar"),plugins.resolve("Failed"+phase+".jar"));
            String extra=phase.equals("Bootstrap") ? "bootstrapper: check.boot.FailingLoad$Bootstrap\n" : "";
            try (var jar=FileSystems.newFileSystem(path)) {
                Files.writeString(jar.getPath("/paper-plugin.yml"),
                        descriptor("Failed"+phase,extra).replace("example.Entry","check.boot.FailingLoad"));
            }
        }
        var workers=new HashMap<String,ExecutorService>();
        var observer=new java.util.logging.Handler() {
            boolean disabled;
            public void publish(java.util.logging.LogRecord record) {
                if ("failure fixture disabled".equals(record.getMessage())) disabled=true;
                if (record.getMessage().startsWith("failure fixture ") && record.getParameters()!=null &&
                        record.getParameters()[0] instanceof ExecutorService worker) workers.put(record.getMessage(),worker);
            }
            public void flush() {}
            public void close() {}
        };
        PluginAccess.LOG.addHandler(observer);
        try { runtime.start(h); }
        finally { PluginAccess.LOG.removeHandler(observer); }
        h.require(workers.keySet().equals(Set.of("failure fixture constructor","failure fixture bootstrap")),
                "constructor and bootstrap both reached the failure point");
        h.require(workers.values().stream().allMatch(ExecutorService::isShutdown),"failed load pools stopped before ready");
        h.require(Bukkit.getServicesManager().load(Runnable.class)==null,"failed constructor service removed");
        h.require(!observer.disabled && runtime.getPlugin("FailedConstructor")==null && runtime.getPlugin("FailedBootstrap")==null,
                "partial plugin never published or disabled");
    }
    private static void disableCascade(BridgeTest h,PluginRuntime runtime,Plugin provider,Plugin dependent,boolean global) {
        var attempts=new ArrayList<Boolean>();
        runtime.registerEvent(PluginDisableEvent.class,new Listener(){},EventPriority.NORMAL,(listener,event)->{
            if (((PluginDisableEvent)event).getPlugin()!=provider) return;
            runtime.enablePlugin(dependent);
            attempts.add(dependent.isEnabled());
        },provider);
        if (global) runtime.disablePlugins(); else runtime.disablePlugin(provider);
        h.require(attempts.equals(List.of(false)) && !dependent.isEnabled() && !provider.isEnabled(),
                "reentrant enable blocked during "+(global ? "global" : "dependency")+" disable");
        h.require(!runtime.labels().contains("soilspigot") &&
                Bukkit.getScheduler().getPendingTasks().stream().noneMatch(task->task.getOwner()==dependent),
                "disabled dependent has no commands or tasks");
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
    private static void checkUpdateShutdown(BridgeTest h,org.bukkit.plugin.Plugin owner,org.bukkit.plugin.Plugin other) throws Exception {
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
        checkUpdateCapacity(h,owner,other);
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
    private static void checkUpdateCapacity(BridgeTest h,Plugin owner,Plugin other) throws Exception {
        try (var scheduler=new Scheduler()) {
            scheduler.enable(owner);
            scheduler.enable(other);
            var field=Scheduler.class.getDeclaredField("workers");
            field.setAccessible(true);
            var pool=(ScheduledThreadPoolExecutor)field.get(scheduler);
            int base=pool.getCorePoolSize();
            var occupied=new CountDownLatch(base-1);
            var release=new CountDownLatch(1);
            var unrelated=new CountDownLatch(1);
            class SlowReply extends CompletableFuture<String> {
                final CountDownLatch waiting=new CountDownLatch(1),done=new CountDownLatch(1);
                @Override public CompletableFuture<String> copy() {
                    return new CompletableFuture<>() {
                        { SlowReply.this.whenComplete((value,error)->{
                            if (error==null) complete(value); else completeExceptionally(error);
                        }); }
                        @Override public String get() throws InterruptedException,ExecutionException {
                            waiting.countDown();
                            return super.get();
                        }
                    };
                }
                void start() {
                    scheduler.runTaskAsynchronously(owner,()->{
                        try { Scheduler.awaitUpdate(this); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        catch (ExecutionException e) { throw new AssertionError(e); }
                        finally { done.countDown(); }
                    });
                    scheduler.heartbeat();
                }
            }
            var first=new SlowReply();
            var second=new SlowReply();
            try {
                for (int i=1;i<base;i++) scheduler.runTaskAsynchronously(owner,()->{
                    occupied.countDown();
                    try { release.await(); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                });
                first.start();
                h.require(occupied.await(5,TimeUnit.SECONDS) && first.waiting.await(5,TimeUnit.SECONDS),"slow update occupies pool");
                scheduler.runTaskAsynchronously(other,unrelated::countDown);
                scheduler.heartbeat();
                h.require(unrelated.await(2,TimeUnit.SECONDS) && !first.isDone(),"unrelated plugin runs before update returns");
                second.start();
                h.require(second.waiting.await(5,TimeUnit.SECONDS) && pool.getCorePoolSize()==base+1 &&
                        pool.getMaximumPoolSize()==base+1,"overlapping waits share one spare");
                first.complete("latest");
                h.require(first.done.await(5,TimeUnit.SECONDS) && pool.getCorePoolSize()==base+1,"remaining lookup keeps spare");
                second.complete("latest");
                h.require(second.done.await(5,TimeUnit.SECONDS) && pool.getCorePoolSize()==base,"last reply restores pool size");
                var error=new IOException("unavailable");
                var failed=new SlowReply();
                var observed=new CompletableFuture<Throwable>();
                scheduler.runTaskAsynchronously(owner,()->{
                    try { Scheduler.awaitUpdate(failed); }
                    catch (ExecutionException e) { observed.complete(e.getCause()); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                });
                scheduler.heartbeat();
                h.require(failed.waiting.await(5,TimeUnit.SECONDS),"pending dev update");
                failed.completeExceptionally(error);
                h.require(observed.get(5,TimeUnit.SECONDS)==error && pool.getCorePoolSize()==base,
                        "failed lookup preserves the cause and restores capacity");
                var abandoned=new SlowReply();
                abandoned.start();
                h.require(abandoned.waiting.await(5,TimeUnit.SECONDS),"update waiter ready before disable");
                scheduler.disable(owner);
                h.require(abandoned.done.await(2,TimeUnit.SECONDS) && !abandoned.isDone() && pool.getMaximumPoolSize()==base,
                        "disable releases only the waiting copy and restores the worker limit");
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
                while (pool.getPoolSize()>base && System.nanoTime()<until) Thread.sleep(10);
                h.require(pool.getPoolSize()<=base,"the excess worker retires without waiting for pool shutdown");
            } finally {
                release.countDown();
                first.complete("latest");
                second.complete("latest");
            }
        }
    }
    private static final String ITEM_BASE="https://raw.githubusercontent.com/Zrips/CMILib/master/Translations/Items/";
    private enum Reply { TIMEOUT, PARTIAL, SHORT, INTERRUPTED, EMPTY, OVERSIZE, UNBOUNDED, COMPLETE, UNKNOWN_LENGTH }
    /** Per-URL transport, with no global handler, DNS lookup or wall-clock waits. */
    private static final class ItemDownload extends URLStreamHandler {
        final Reply reply;
        final byte[] bytes;
        final InputStream body=new InputStream() {
            public int read() throws IOException {
                if (reply==Reply.INTERRUPTED && offset>=5) throw new IOException("connection reset mid-body");
                return offset==bytes.length ? -1 : bytes[offset++] & 255;
            }
            public void close() { closed=true; }
        };
        HttpURLConnection connection;
        int offset;
        boolean attempted,acquired,closed;
        ItemDownload(Reply reply) {
            this.reply=reply;
            bytes=switch(reply) {
                case EMPTY -> new byte[0];
                case OVERSIZE,UNBOUNDED -> new byte[2*1024*1024+1];
                default -> "STONE: 石头\nDIRT: 泥土\n".getBytes(StandardCharsets.UTF_8);
            };
        }
        URL url(String address) throws MalformedURLException { return new URL(null,address,this); }
        protected URLConnection openConnection(URL url) {
            return connection=new HttpURLConnection(url) {
                public void connect() throws IOException {
                    attempted=true;
                    if (reply==Reply.TIMEOUT) throw new SocketTimeoutException("connect timed out");
                    connected=true;
                }
                public int getResponseCode() throws IOException {
                    connect();
                    return reply==Reply.PARTIAL ? HTTP_PARTIAL : HTTP_OK;
                }
                public int getContentLength() {
                    return reply==Reply.UNKNOWN_LENGTH || reply==Reply.UNBOUNDED ? -1 : bytes.length+(reply==Reply.SHORT ? 1 : 0);
                }
                public long getContentLengthLong() { return getContentLength(); }
                public InputStream getInputStream() throws IOException { connect();acquired=true;return body; }
                public void disconnect() { connected=false; }
                public boolean usingProxy() { return false; }
            };
        }
    }
    private static void checkItemDownloads(BridgeTest h,Path root) throws Exception {
        byte[] previous="STONE: 原有翻译\n".getBytes(StandardCharsets.UTF_8);
        for (var reply:Reply.values()) {
            var dir=Files.createDirectory(root.resolve("item-download-"+reply));
            String language=switch(reply) {
                case COMPLETE -> "RU";
                case UNKNOWN_LENGTH -> "ES";
                default -> "CN";
            };
            var target=dir.resolve("items_"+language+".yml");
            Files.write(target,previous);
            var source=new ItemDownload(reply);
            boolean success=reply==Reply.COMPLETE || reply==Reply.UNKNOWN_LENGTH;
            boolean opened=false;
            // CMILib opens its truncating destination only after obtaining the input stream.
            try (var in=CmiAccess.openDownload(source.url(ITEM_BASE+target.getFileName()))) {
                opened=true;
                try (var out=Files.newOutputStream(target)) { in.transferTo(out); }
                if (!success) throw new AssertionError("accepted failed item download "+reply);
            } catch (IOException failure) {
                if (success || opened) throw failure;
            }
            int expected=switch(reply) {
                case TIMEOUT,PARTIAL,OVERSIZE -> 0;
                case INTERRUPTED -> 5;
                default -> source.bytes.length;
            };
            h.require(source.attempted && source.connection.getConnectTimeout()==1000 &&
                    source.connection.getReadTimeout()==1500 && source.offset==expected &&
                    (!source.acquired || source.closed),"bounded CMILib download and stream cleanup "+reply);
            try (var entries=Files.list(dir)) {
                h.require(entries.toList().equals(List.of(target)) &&
                        Arrays.equals(Files.readAllBytes(target),success ? source.bytes : previous),
                        "CMILib item translation changes only on complete response "+reply);
            }
        }
        for (String other:List.of(ITEM_BASE+"items_CN.yml?source=other",ITEM_BASE+"other.yml",
                ITEM_BASE.replace("raw.githubusercontent.com","example.invalid")+"items_CN.yml")) {
            var source=new ItemDownload(Reply.COMPLETE);
            try (var in=CmiAccess.openDownload(source.url(other))) {
                h.require(in==source.body && source.offset==0 && source.connection.getConnectTimeout()==0 &&
                        source.connection.getReadTimeout()==0,"unrelated URL retains original stream "+other);
            }
        }
    }
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]),root=Files.createTempDirectory(out,"lifecycle-");
        var h=new BridgeTest(root);
        checkItemDownloads(h,root);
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
            failedLoads(h,b,plugins);
            var boot=b.getPlugin("SoilBootstrap");
            h.require(boot!=null && !boot.isEnabled(),"post-world plugin waits for ready");
            b.ready();
            var welcome=b.getPlugin("SoilWelcome");
            var spigot=b.getPlugin("SoilSpigot");
            var paper=b.getPlugin("SoilPaper");
            h.require(boot.isEnabled() && welcome.isEnabled() && spigot.isEnabled() && paper.isEnabled(),"successfully bootstrapped");
            checkUpdateShutdown(h,welcome,spigot);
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
            disableCascade(h,b,welcome,spigot,false);
            h.require(!world.hasMetadata("example") && !block.hasMetadata("example"),"metadata retired on disable");
            h.require(!boot.isEnabled() && !spigot.isEnabled() && !paper.isEnabled() && !welcome.isEnabled(),"disable required dependents");
            h.require(worker.awaitTermination(3,TimeUnit.SECONDS),"plugin-owned pool reclaimed");
            h.require(!b.labels().contains("soilhello") && !b.labels().contains("soilspigot"),"commands detached");
            b.enablePlugin(welcome);
            b.enablePlugin(spigot);
            h.require(welcome.isEnabled() && spigot.isEnabled(),"explicit enable works after dependency shutdown");
            disableCascade(h,b,welcome,spigot,true);
            var nestedEnable=new java.util.concurrent.atomic.AtomicBoolean();
            welcome.getClass().getField("enableHook").set(welcome,(Runnable)()->{
                b.enablePlugin(spigot);
                nestedEnable.set(spigot.isEnabled() && b.labels().contains("soilspigot"));
                throw new IllegalStateException("intentional provider failure after nested enable");
            });
            b.enablePlugin(welcome);
            h.require(nestedEnable.get() && !welcome.isEnabled() && b.getPlugin("SoilWelcome")==null,
                    "provider failed after enabling its dependent");
            h.require(!spigot.isEnabled() && !b.labels().contains("soilspigot") &&
                    Bukkit.getScheduler().getPendingTasks().stream().noneMatch(task->task.getOwner()==spigot),
                    "provider failure rolls back nested dependent, commands and tasks");
        } finally { b.close(); }
        System.out.println("PASS "+h.checks+" descriptor, bootstrap and lifecycle checks");
    }
}

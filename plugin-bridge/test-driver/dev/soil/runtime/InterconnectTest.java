package dev.soil.runtime;

import dev.soil.api.Soil;
import dev.soil.api.Soil.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.bukkit.Bukkit;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.Plugin;

final class InterconnectTest {
    private static void fails(Class<? extends Throwable> expected,Callable<?> call) {
        try { call.call(); }
        catch (Throwable t) {
            if (expected.isInstance(t)) return;
            throw new AssertionError("Unexpected exception",t);
        }
        throw new AssertionError("Expected "+expected.getName());
    }
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> CompletableFuture<byte[]> failStage(Throwable problem) throws T {
        throw (T) problem;
    }

    private static void failedRegistration(BridgeTest host,Interconnect bus,Endpoint port,Endpoint mod) {
        var failure=new Throwable("direct handler failure");
        var retained=new ArrayList<String>();
        for (boolean attaching : new boolean[]{false,true}) {
            try (var broken=mod.listenAsync("broken",(sender,data)->{
                if (!attaching) return failStage(failure);
                return new CompletableFuture<byte[]>() {
                    @Override public CompletableFuture<byte[]> whenComplete(
                            java.util.function.BiConsumer<? super byte[],? super Throwable> action) {
                        return failStage(failure);
                    }
                };
            }); var echo=mod.listen("sibling",(sender,data)->data)) {
                host.require(bus.channelsIdle(),"previous reservation still active");
                var bad=port.request("mod:soilcheck/broken",new byte[0]);
                var next=port.request("mod:soilcheck/sibling",new byte[]{7});
                host.require(bus.beginTick()==2,"unexpected channel batch");
                // Stay in one tick. The next beginTick would reap the leaked reservation.
                bus.drain(1);
                bus.drain(1);
                host.require(bad.isCompletedExceptionally() && bad.handle((v,t)->t==failure).join()
                        && Arrays.equals(next.getNow(null),new byte[]{7}),"failed handler affected another request");
                if (!bus.channelsIdle()) retained.add(attaching ? "whenComplete" : "handle");
            }
        }
        host.require(retained.isEmpty(),"deferred reservations retained "+retained);
    }
    private static void fatalRequests(BridgeTest host,Interconnect bus,Endpoint port,Endpoint mod,Plugin plugin) {
        var failures=new ArrayList<String>();
        var previous=Thread.currentThread().getContextClassLoader();
        var senderLoader=plugin.getClass().getClassLoader();
        try (var echo=mod.listen("after_fatal",(sender,data)->data)) {
            for (String phase : List.of("sync","handle","whenComplete")) {
                var marker=new InternalError("synthetic fatal "+phase);
                var late=new CompletableFuture<byte[]>() {
                    @Override public CompletableFuture<byte[]> whenComplete(
                            java.util.function.BiConsumer<? super byte[],? super Throwable> action) {
                        super.whenComplete(action);
                        throw marker;
                    }
                };
                try (var broken=phase.equals("sync") ? mod.listen("fatal",(sender,data)->{ throw marker; }) :
                        mod.listenAsync("fatal",(sender,data)->{
                            if (phase.equals("handle")) throw marker;
                            return late;
                        })) {
                    var bad=port.request("mod:soilcheck/fatal",new byte[]{1});
                    var observed=bad.handle((v,t)->t==marker && host.primary() &&
                            Thread.currentThread().getContextClassLoader()==senderLoader);
                    host.require(bus.beginTick()==1 && !bad.isDone(),"fatal request entry "+phase);
                    try { bus.drain(1); throw new AssertionError("suppressed fatal "+phase); }
                    catch (InternalError actual) {
                        host.require(actual==marker && Thread.currentThread().getContextClassLoader()==previous,
                                "fatal identity or loader "+phase);
                    }
                    // A later tick can mask a retained reservation. Never wait on the failed request.
                    if (!bad.isDone()) failures.add(phase);
                    else if (!observed.getNow(false)) failures.add(phase+" wrong delivery");
                    host.require(bus.channelsIdle(),"fatal reservation retained "+phase);
                    if (phase.equals("whenComplete")) late.complete(new byte[]{9});
                    var next=port.request("mod:soilcheck/after_fatal",new byte[]{7});
                    host.require(bus.beginTick()==1,"unexpected delivery after fatal "+phase);
                    bus.drain(1);
                    host.require(Arrays.equals(next.getNow(null),new byte[]{7}) && bus.channelsIdle(),
                            "channel blocked after fatal "+phase);
                }
            }
        }
        host.require(failures.isEmpty(),"unfinished fatal requests "+failures);
    }
    private static void channelShutdown(BridgeTest host,PluginRuntime bridge,Endpoint port,Endpoint mod) throws Exception {
        var bus=bridge.bus;
        var response=new CompletableFuture<byte[]>();
        var listener=mod.listenAsync("quiet",(sender,data)->response);
        host.require(bus.channelsIdle(),"an idle snapshot leaves submissions open");
        var queued=port.request("mod:soilcheck/quiet",new byte[0]);
        host.require(!bus.channelsIdle() && !bus.tryQuiesce(),"zero-byte requests block shutdown");
        host.cycle(bridge);
        host.require(!bus.channelsIdle() && !bus.tryQuiesce(),"a deferred reply still blocks shutdown");
        response.complete(new byte[]{9});
        host.cycle(bridge);
        host.require(queued.get(1,TimeUnit.SECONDS)[0]==9 && bus.channelsIdle(),"delivery releases the reservation");

        // Both orders are legal. An accepted worker submission must prevent the stop.
        var start=new CompletableFuture<Void>();
        var worker=start.thenApplyAsync(v->port.hasPermissionAsync(host.user,"check.allowed"));
        start.complete(null);
        boolean paused=bus.tryQuiesce();
        var lookup=worker.get(2,TimeUnit.SECONDS);
        host.require(paused==lookup.isCompletedExceptionally(),"submission and shutdown have a single winner");
        if (!paused) {
            host.cycle(bridge);
            host.require(lookup.get(1,TimeUnit.SECONDS) && bus.tryQuiesce(),"accepted work drains before retry");
        }
        var blocked=CompletableFuture.supplyAsync(()->List.of(port.request("mod:soilcheck/quiet",new byte[0]),
                mod.hasPermissionAsync(host.user,"check.allowed"))).get(2,TimeUnit.SECONDS);
        host.require(blocked.stream().allMatch(f->f.isCompletedExceptionally() &&
                f.handle((v,t)->t instanceof IllegalStateException).join()) && bus.channelsIdle(),
                "quiescing rejects both worker entry points without queueing");
        bus.resumeChannels();
        var retry=port.request("mod:soilcheck/quiet",new byte[0]);
        var allowed=mod.hasPermissionAsync(host.user,"check.allowed");
        for (int i=0;i<3;i++) host.cycle(bridge);
        host.require(retry.get(1,TimeUnit.SECONDS)[0]==9 && allowed.get(1,TimeUnit.SECONDS) && bus.channelsIdle(),
                "aborting shutdown restores requests and permission checks");
        listener.close();
    }
    private static void channelLifetime(BridgeTest host,PluginRuntime bridge,Endpoint mod,Plugin plugin) throws Exception {
        var port=Soil.plugin(plugin);
        var previous=Thread.currentThread().getContextClassLoader();
        var loader=plugin.getClass().getClassLoader();
        var binding=new AtomicReference<Subscription>();
        var rotating=new Handler() {
            Runnable afterRotation=()->{};
            public byte[] handle(String sender,byte[] data) {
                if (data[0]==0) {
                    binding.get().close();
                    binding.set(mod.listen("rotate",this));
                    afterRotation.run();
                }
                return data;
            }
        };
        binding.set(mod.listen("rotate",rotating));
        var stale=port.request("mod:soilcheck/rotate",new byte[]{0});
        host.cycle(bridge);
        host.require(stale.isCancelled(),"re-registering the same handler cancels its in-flight reply");
        fails(CancellationException.class,()->port.call("mod:soilcheck/rotate",new byte[]{0}));
        var failure=new IllegalArgumentException("handler failed");
        rotating.afterRotation=()->{ throw failure; };
        var staleFailure=port.request("mod:soilcheck/rotate",new byte[]{0});
        host.cycle(bridge);
        host.require(staleFailure.isCancelled(),"a replaced handler cannot deliver its failure to a queued request");
        fails(CancellationException.class,()->port.call("mod:soilcheck/rotate",new byte[]{0}));
        var fatal=new InternalError("synthetic fatal handler error");
        rotating.afterRotation=()->{ throw fatal; };
        fails(InternalError.class,()->port.call("mod:soilcheck/rotate",new byte[]{0}));
        var staleFatal=port.request("mod:soilcheck/rotate",new byte[]{0});
        try { bridge.bus.drain(bridge.bus.beginTick()); throw new AssertionError("swallowed fatal after rotation"); }
        catch (InternalError thrown) { host.require(thrown==fatal,"changed fatal after rotation"); }
        host.require(staleFatal.isCancelled() && bridge.bus.channelsIdle(),"retired channel delivered a fatal reply");
        host.require(port.call("mod:soilcheck/rotate",new byte[]{1})[0]==1,"direct calls reach the new registration");
        var fresh=port.request("mod:soilcheck/rotate",new byte[]{1});
        host.cycle(bridge);
        host.require(fresh.get(1,TimeUnit.SECONDS)[0]==1,"the new registration accepts fresh requests");

        var cancelled=port.request("mod:soilcheck/rotate",new byte[]{1});
        var onCancel=cancelled.handle((v,t)->t instanceof CancellationException && host.primary() &&
                Thread.currentThread().getContextClassLoader()==loader);
        binding.get().close();
        host.require(onCancel.get(1,TimeUnit.SECONDS) && Thread.currentThread().getContextClassLoader()==previous,
                "cancellation uses the sender loader and restores the closer's loader");
        var throwing=mod.listen("throwing",(sender,data)->{ throw failure; });
        fails(IllegalArgumentException.class,()->port.call("mod:soilcheck/throwing",new byte[0]));
        var onFailure=port.request("mod:soilcheck/throwing",new byte[0]).handle((v,t)->t==failure &&
                host.primary() && Thread.currentThread().getContextClassLoader()==loader);
        host.cycle(bridge);
        host.require(onFailure.get(1,TimeUnit.SECONDS) && Thread.currentThread().getContextClassLoader()==previous,
                "handler failure uses the sender loader and restores the tick's loader");
        throwing.close();

        var restart=mod.listen("restart",(sender,data)->{
            bridge.disablePlugin(plugin);
            bridge.enablePlugin(plugin);
            return data;
        });
        var retired=port.request("mod:soilcheck/restart",new byte[0]);
        host.cycle(bridge);
        host.require(retired.isCancelled() && Soil.plugin(plugin)!=port,
                "a handler cannot deliver to a sender from a previous enable cycle");
        restart.close();

        var active=Soil.plugin(plugin);
        var source=mod.permissions((player,node)->{
            if (!node.equals("case.retire")) return Decision.UNSET;
            bridge.disablePlugin(plugin);
            bridge.enablePlugin(plugin);
            return Decision.ALLOW;
        });
        var lookup=active.hasPermissionAsync(host.user,"case.retire");
        host.cycle(bridge);
        host.require(Soil.plugin(plugin)!=active && lookup.isCancelled(),
                "a permission result cannot cross the requesting plugin's disable");
        var direct=Soil.plugin(plugin);
        boolean effective=direct.hasPermission(host.user,"case.retire");
        var explicit=Soil.plugin(plugin);
        var decision=explicit.explicitPermission(host.user,"case.retire");
        source.close();
        host.require(direct!=explicit && Soil.plugin(plugin)!=explicit && !effective && decision==Decision.DENY,
                "retired requester effective="+effective+" explicit="+decision);
        var replacement=Soil.plugin(plugin).hasPermissionAsync(host.user,"check.allowed");
        host.cycle(bridge);
        host.require(replacement.get(1,TimeUnit.SECONDS),"permission requests resume with the new port");
    }
    private static void exportOwnerLifetime(BridgeTest host,PluginRuntime bridge,Endpoint mod,Plugin plugin) {
        var leaked=new ArrayList<String>();
        for (boolean restart:new boolean[]{false,true}) {
            var previous=Soil.plugin(plugin);
            int[] calls={0};
            boolean granted;
            try (var source=mod.permissions((id,node)->{
                if (!host.user.equals(id) || !node.equals("soil.welcome")) return Decision.UNSET;
                bridge.disablePlugin(plugin);
                if (restart) bridge.enablePlugin(plugin);
                calls[0]++;
                return Decision.ALLOW;
            })) {
                granted=bridge.pluginPermission(host.user,"soil.welcome");
            }
            host.require(calls[0]==1 && plugin.isEnabled()==restart,
                    "export owner transition restart="+restart+" calls="+calls[0]);
            if (!restart) {
                host.require(!bridge.pluginPermission(host.user,"soil.welcome"),"disabled export owner");
                bridge.enablePlugin(plugin);
            }
            host.require(Soil.plugin(plugin)!=previous && bridge.pluginPermission(host.user,"soil.welcome"),
                    "new export owner cycle grants a fresh query");
            if (granted) leaked.add(restart ? "restart" : "disable");
        }
        host.require(leaked.isEmpty(),"stale export owner grants="+leaked);
    }
    private static void providerLifetime(BridgeTest host,PluginRuntime runtime,Endpoint plugin,Endpoint mod) throws Exception {
        var stale=new AtomicReference<Subscription>();
        var replaced=new AtomicReference<Subscription>();
        var calls=new AtomicInteger();
        PermissionSource lookup=(id,node)->{
            if (!node.equals("case.source")) return Decision.UNSET;
            host.require(host.primary(),"queries run on the server thread");
            calls.incrementAndGet();
            return Decision.ALLOW;
        };
        var first=mod.permissions((id,node)->{
            if (node.equals("case.source") && replaced.get()==null) {
                stale.get().close();
                replaced.set(plugin.permissions(lookup));
            }
            return Decision.UNSET;
        });
        stale.set(plugin.permissions(lookup));
        var request=CompletableFuture.supplyAsync(()->mod.hasPermissionAsync(host.user,"case.source"))
                .get(2,TimeUnit.SECONDS);
        host.cycle(runtime);
        host.require(!request.get(1,TimeUnit.SECONDS) && calls.get()==0,
                "a closed source and its replacement are both skipped for the in-flight query");
        stale.get().close();
        host.require(mod.explicitPermission(host.user,"case.source")==Decision.ALLOW && calls.get()==1,
                "stale close cannot remove the new subscription to the same provider");
        first.close();
        replaced.get().close();
        host.require(!runtime.bus.hasProviders() && mod.explicitPermission(host.user,"case.source")==Decision.UNSET,
                "last unsubscribe clears callback and published provider state");
        var self=new AtomicReference<Subscription>();
        self.set(mod.permissions((id,node)->{
            self.get().close();
            return Decision.ALLOW;
        }));
        var withdrawn=plugin.explicitPermission(host.user,"case.withdrawn");
        var earlier=mod.permissions((id,node)->Decision.ALLOW);
        var closer=plugin.permissions((id,node)->{ earlier.close();return Decision.UNSET; });
        var revoked=mod.explicitPermission(host.user,"case.revoked");
        closer.close();
        self.set(mod.permissions((id,node)->{ self.get().close();return Decision.DENY; }));
        var denied=plugin.explicitPermission(host.user,"case.denied");
        host.require(withdrawn==Decision.UNSET && revoked==Decision.UNSET && denied==Decision.DENY,
                "provider lifetime withdrawn="+withdrawn+" revoked="+revoked+" denied="+denied);
        var other=mod.permissions((id,node)->Decision.ALLOW);
        self.set(plugin.permissions((id,node)->{ self.get().close();return Decision.ALLOW; }));
        host.require(mod.explicitPermission(host.user,"case.other")==Decision.ALLOW,"independent live grant survives");
        other.close();
    }
    // Providers may install a different PermissibleBase and later restore the
    // original one. Only the owner thread may re-index a delegate's attachments.
    private static void delegateLifetime(BridgeTest host,PluginRuntime bridge,Endpoint mod,Plugin plugin) throws Exception {
        var player=Bukkit.getPlayer(host.user);
        var permission=org.bukkit.craftbukkit.entity.CraftHumanEntity.class.getDeclaredField("perm");
        if (!permission.trySetAccessible()) throw new AssertionError("player delegate");
        var initial=(org.bukkit.permissions.PermissibleBase)permission.get(player);
        var temporary=new org.bukkit.permissions.PermissibleBase(player) {
            @Override public Set<org.bukkit.permissions.PermissionAttachmentInfo> getEffectivePermissions() {
                if (!host.primary()) throw new AssertionError("worker enumerated delegate permissions");
                return super.getEffectivePermissions();
            }
        };
        var original=player.addAttachment(plugin,"case.original",true);
        var removals=new AtomicInteger();
        original.setRemovalCallback(a->removals.incrementAndGet());
        try {
            host.require(mod.explicitPermission(host.user,"case.original")==Decision.ALLOW &&
                    player.hasPermission("case.original"),"initial attachment visible");
            var vanilla=new org.bukkit.permissions.PermissibleBase(player);
            permission.set(player,vanilla);
            try {
                host.require(vanilla.hasPermission("soil.welcome") &&
                        mod.explicitPermission(host.user,"soil.welcome")==Decision.UNSET,
                        "a plain replacement delegate does not turn Bukkit defaults into Forge grants");
            } finally {
                permission.set(player,initial);
                vanilla.clearPermissions();
            }
            host.require(mod.hasPermission(host.user,"case.original"),"re-index initial delegate");
            var pending=mod.hasPermissionAsync(host.user,"case.original");
            permission.set(player,temporary);
            host.require(!CompletableFuture.supplyAsync(()->player.hasPermission("case.original")).get(2,TimeUnit.SECONDS),
                    "worker rejects attachment snapshot from the previous delegate");
            host.cycle(bridge);
            host.require(!pending.get(1,TimeUnit.SECONDS) && !player.hasPermission("case.original") &&
                    mod.explicitPermission(host.user,"case.original")==Decision.UNSET,
                    "queued and synchronous checks use the current delegate");
            var added=player.addAttachment(plugin,"case.temporary",true);
            added.setRemovalCallback(a->removals.incrementAndGet());
            host.require(player.hasPermission("case.temporary") &&
                    mod.explicitPermission(host.user,"case.temporary")==Decision.ALLOW,"replacement grant");
            permission.set(player,initial);
            host.require(!CompletableFuture.supplyAsync(()->player.hasPermission("case.temporary")).get(2,TimeUnit.SECONDS),
                    "retired delegate no longer feeds the worker snapshot");
            host.require(!mod.hasPermission(host.user,"case.temporary") &&
                    mod.explicitPermission(host.user,"case.temporary")==Decision.UNSET &&
                    mod.explicitPermission(host.user,"case.original")==Decision.ALLOW,
                    "restoring the delegate also restores its own grants");
            host.require(added.remove() && !added.remove() && !temporary.hasPermission("case.temporary") &&
                    removals.get()==1,"remove an attachment still owned by an inactive delegate exactly once");
            host.require(CompletableFuture.supplyAsync(()->player.hasPermission("case.original")).get(2,TimeUnit.SECONDS),
                    "owner republishes the restored grant");
            var forwarded=player.addAttachment(plugin,"case.forwarded",true);
            var routed=new AtomicInteger();
            var facade=new org.bukkit.permissions.PermissibleBase(player) {
                @Override public void removeAttachment(PermissionAttachment a) {
                    if (a!=forwarded) { super.removeAttachment(a);return; }
                    routed.incrementAndGet();
                    initial.removeAttachment(a);
                }
            };
            permission.set(player,facade);
            try {
                host.require(forwarded.remove() && routed.get()==1 && !initial.hasPermission("case.forwarded"),
                        "an active delegate can take over an existing attachment");
            } finally {
                permission.set(player,temporary);
                facade.clearPermissions();
            }
            bridge.disablePlugin(plugin);
            permission.set(player,initial);
            host.require(!initial.hasPermission("case.original") && !mod.hasPermission(host.user,"case.original")
                    && removals.get()==2,"disabling the plugin cleans attachments on the original delegate");
        } finally {
            permission.set(player,initial);
            temporary.clearPermissions();
        }
    }
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]),dir=Files.createTempDirectory(out,"interop-");
        Files.createDirectory(dir.resolve("plugins"));
        Files.copy(out.resolve("test-bukkit.jar"),dir.resolve("plugins/bukkit.jar"));
        var nativeRule=new AtomicReference<>(Decision.UNSET);
        var present=new AtomicBoolean(true);
        var host=new BridgeTest(dir) {
            @Override public dev.soil.contract.Bridge.User user(UUID id) {
                if (!primary()) throw new AssertionError("worker touched live player");
                return present.get() ? super.user(id) : null;
            }
            @Override public List<UUID> online() { return present.get() ? super.online() : List.of(); }
            @Override public boolean nativeRoute(String key) {
                return key.equals("soil.welcome") && nativeRule.get()!=Decision.UNSET;
            }
            @Override public boolean loadedMod(String name) { return name.equals("soilcheck"); }
            @Override public List<PermissionLink> permissionLinks() {
                return java.util.stream.IntStream.range(0,14)
                        .mapToObj(i->new PermissionLink("case.test"+i,"mod.route"+i,PermissionKind.MAPPED)).toList();
            }
            @Override public String permissionName(String node) { return node.equals("check.native") ? "check.alias" : node; }
            @Override public String mappedPermission(String key) { return key.equals("check.alias") ? "check.native" : null; }
            @Override public Decision forgePermission(UUID player,String node) {
                if (!primary()) throw new AssertionError("worker entered native permission resolver");
                return switch(node) {
                    case "soil.welcome" -> nativeRule.get();
                    case "check.allowed" -> Decision.ALLOW;
                    case "check.forbidden" -> Decision.DENY;
                    default -> Decision.UNSET;
                };
            }
        };
        var bridge=new PluginRuntime();
        try {
            host.require(!Soil.available(),"no early binding");
            bridge.start(host);
            bridge.ready();
            var plugin=bridge.getPlugin("SoilWelcome");
            var player=Bukkit.getPlayer(host.user);
            var port=Soil.plugin(plugin);
            var mod=Soil.mod("soilcheck");
            failedRegistration(host,bridge.bus,port,mod);
            fatalRequests(host,bridge.bus,port,mod,plugin);
            channelShutdown(host,bridge,port,mod);
            providerLifetime(host,bridge,port,mod);
            var grant=player.addAttachment(plugin,"soil.welcome",true);
            nativeRule.set(Decision.DENY);
            host.require(!bridge.pluginPermission(host.user,"soil.welcome") &&
                    !mod.hasPermission(host.user,"soil.welcome"),"same-name native denial applies to the exported plugin node");
            var ownerRule=CompletableFuture.supplyAsync(()->mod.hasPermissionAsync(host.user,"soil.welcome"))
                    .get(2,TimeUnit.SECONDS);
            nativeRule.set(Decision.ALLOW);
            host.cycle(bridge);
            host.require(ownerRule.get(1,TimeUnit.SECONDS) && bridge.pluginPermission(host.user,"soil.welcome"),
                    "the owner evaluates the native decision at execution");
            grant.remove();
            nativeRule.set(Decision.UNSET);
            var catalog=port.permissionLinks();
            host.require(catalog.size()==14 && catalog.equals(mod.permissionLinks()),"same immutable node catalog");
            fails(UnsupportedOperationException.class,()->catalog.remove(0));
            var console=new dev.soil.contract.Bridge.Sender(null,s->{},true);
            var visitor=new dev.soil.contract.Bridge.Sender(host.user,s->{},false);
            host.require(bridge.diagnostics(new String[]{"nodes"}).size()==13 &&
                    bridge.diagnostics(new String[]{"nodes","*","2"}).size()==3,"twelve links per page");
            host.require(bridge.diagnostics(new String[]{"nodes","MOD.ROUTE13"}).get(1)
                    .equals("  MAPPED plugin=case.test13 forge=mod.route13"),"search Forge names");
            host.require(bridge.diagnostics(new String[]{"nodes","case.test13"}).size()==2 &&
                    bridge.diagnostics(new String[]{"nodes","absent"}).size()==1,"filter plugin names");
            host.require(bridge.diagnostics(new String[]{"nodes","*","0"}).get(0).startsWith("Usage:") &&
                    bridge.diagnostics(new String[]{"nodes","*","3"}).get(0).contains("out of range"),"page bounds");
            host.require(bridge.complete(console,"soilplugins",new String[]{"nodes","case.test13"}).equals(List.of("case.test13")) &&
                    bridge.complete(console,"soilplugins",new String[]{"permission","Example","mod.route13"}).equals(List.of("mod.route13")),
                    "authorized permission completions");
            host.require(bridge.complete(visitor,"soilplugins",new String[]{"nodes","case"}).isEmpty() &&
                    !bridge.command(visitor,"soilplugins",new String[]{"nodes"}),"no node enumeration without permission");
            host.require(port==Soil.plugin(plugin) && port.address().equals("plugin:soilwelcome"),"endpoint identity");
            fails(IllegalArgumentException.class,()->Soil.mod("unknown"));
            fails(IllegalStateException.class,()->Soil.plugin(new Object()));
            var received=new AtomicInteger();
            var sub=mod.listen("echo",(sender,data)->{
                host.require(sender.equals(port.address()) && host.primary(),"verified origin and owner");
                received.incrementAndGet();
                data[0]++;
                return data;
            });
            byte[] source={7};
            host.require(port.call("mod:soilcheck/echo",source)[0]==8 && source[0]==7,"copied payload");
            var route=port.listen("reply",(sender,data)->{
                host.require(sender.equals("mod:soilcheck"),"reply sender");
                return new byte[]{11};
            });
            host.require(mod.call("plugin:soilwelcome/reply",source)[0]==11,"reverse call");
            Handler same=(sender,data)->data;
            var old=port.listen("again",same);
            old.close();
            var replacement=port.listen("again",same);
            old.close();
            host.require(mod.call("plugin:soilwelcome/again",source)[0]==7,"stale close retains new binding");
            var nested=new AtomicReference<CompletableFuture<byte[]>>();
            port.listen("batch",(sender,data)->{
                replacement.close();
                nested.set(port.request("mod:soilcheck/echo",source));
                return data;
            });
            var first=mod.request("plugin:soilwelcome/batch",source);
            var removed=mod.request("plugin:soilwelcome/again",source);
            host.cycle(bridge);
            host.require(first.isDone() && removed.isCancelled() && !nested.get().isDone(),"defer nested requests after cancellation");
            host.cycle(bridge);
            host.require(nested.get().join()[0]==8,"next tick delivery");
            fails(IllegalArgumentException.class,()->port.call("mod:soilcheck/echo",new byte[Soil.MAX_BYTES+1]));
            fails(IllegalArgumentException.class,()->mod.listen("???",(s,data)->data));
            fails(IllegalStateException.class,()->mod.listen("echo",(s,data)->data));
            fails(NoSuchElementException.class,()->mod.call("plugin:soilwelcome/missing",source));
            mod.listen("loop",(s,data)->mod.call("mod:soilcheck/loop",data));
            fails(IllegalStateException.class,()->port.call("mod:soilcheck/loop",source));
            var later=CompletableFuture.supplyAsync(()->port.request("mod:soilcheck/echo",source)).get(2,TimeUnit.SECONDS);
            source[0]=80;
            host.require(received.get()==2 && !later.isDone(),"async deferral");
            host.cycle(bridge);
            host.require(later.get(1,TimeUnit.SECONDS)[0]==8,"snapshot at submission");
            var worker=new CompletableFuture<byte[]>();
            var async=mod.listenAsync("delayed",(origin,data)->{
                host.require(host.primary() && origin.equals(port.address()),"owner starts async responder");
                return worker;
            });
            var published=port.channels();
            var asyncInfo=new Channel("mod:soilcheck/delayed",true);
            host.require(published.equals(mod.channels()) && published.contains(asyncInfo) &&
                    published.contains(new Channel("plugin:soilwelcome/reply",false)),"discover both channel modes");
            fails(UnsupportedOperationException.class,()->published.remove(0));
            var ownerOnly=CompletableFuture.runAsync(()->{
                fails(IllegalStateException.class,port::channels);
                fails(IllegalStateException.class,port::permissionLinks);
            });
            ownerOnly.get(2,TimeUnit.SECONDS);
            fails(IllegalStateException.class,()->port.call("mod:soilcheck/delayed",source));
            var deferred=port.request("mod:soilcheck/delayed",source);
            var ownerDelivery=deferred.thenApply(reply->host.primary() &&
                    Thread.currentThread().getContextClassLoader()==plugin.getClass().getClassLoader());
            host.cycle(bridge);
            host.require(!deferred.isDone(),"async handler nonblocking");
            byte[] answer={27};
            CompletableFuture.runAsync(()->worker.complete(answer)).get(4,TimeUnit.SECONDS);
            answer[0]=99;
            host.require(!deferred.isDone(),"reply waits for owner");
            host.cycle(bridge);
            host.require(ownerDelivery.get(1,TimeUnit.SECONDS) && deferred.join()[0]==27,"owned delivery and copied reply");
            async.close();
            host.require(!port.channels().contains(asyncInfo) && published.contains(asyncInfo),"channel snapshot detached");
            var never=new CompletableFuture<byte[]>();
            var orphan=mod.listenAsync("delayed",(s,v)->never);
            var pendingStage=port.request("mod:soilcheck/delayed",source);
            host.cycle(bridge);
            orphan.close();
            never.complete(source);
            host.cycle(bridge);
            host.require(pendingStage.isCancelled(),"closing listener cancels a delayed reply");
            var slow=new CompletableFuture<byte[]>();
            var timed=mod.listenAsync("slow",(s,v)->slow);
            var expired=port.request("mod:soilcheck/slow",source);
            host.cycle(bridge);
            bridge.bus.drain(bridge.bus.beginTick(System.nanoTime()+TimeUnit.SECONDS.toNanos(31)));
            host.require(expired.isCompletedExceptionally() && expired.handle((v,t)->t instanceof TimeoutException).join(),
                    "timed out and released");
            slow.complete(source);
            host.require(expired.isCompletedExceptionally(),"late response cannot resurrect a timeout");
            timed.close();
            mod.listenAsync("oversize",(s,v)->CompletableFuture.completedFuture(new byte[Soil.MAX_BYTES+1]));
            mod.listenAsync("failed",(s,v)->CompletableFuture.failedFuture(new IllegalArgumentException("fixture")));
            var large=port.request("mod:soilcheck/oversize",source);
            var wrong=port.request("mod:soilcheck/failed",source);
            for(int i=0;i<5;i++) host.cycle(bridge);
            host.require(large.isCompletedExceptionally() && wrong.isCompletedExceptionally(),"oversized and failed replies");
            var pending=mod.request("plugin:soilwelcome/reply",new byte[0]);
            route.close();
            host.require(pending.isCancelled(),"unsubscribed request");
            port.listen("reply",(sender,data)->data);
            route.close();
            host.require(mod.call("plugin:soilwelcome/reply",source)[0]==80,"stale registration");
            host.require(port.hasPermission(host.user,"check.allowed") && !port.hasPermission(host.user,"check.forbidden"),"Forge delegation");
            host.require(port.explicitPermission(host.user,"soil.welcome")==Decision.UNSET,"defaults are not explicit grants");
            PermissionAttachment attachment=player.addAttachment(plugin);
            attachment.setPermission("check.allowed",false);
            attachment.setPermission("check.forbidden",true);
            attachment.setPermission("custom.test",true);
            attachment.setPermission("check.native",true);
            host.require(mod.hasPermission(host.user,"check.alias") && mod.hasPermission(host.user,"check.native"),"native grant visible under alias");
            attachment.setPermission("check.alias",false);
            host.require(!player.hasPermission("check.native") && !player.hasPermission("check.alias"),"alias denies native grant");
            attachment.setPermission("check.native",false);
            attachment.setPermission("check.alias",true);
            host.require(mod.explicitPermission(host.user,"check.native")==Decision.DENY &&
                    mod.explicitPermission(host.user,"check.alias")==Decision.DENY,"native denial wins on both sides");
            host.require(!player.hasPermission("check.allowed") && !player.hasPermission("check.forbidden"),"no bypass");
            host.require(mod.explicitPermission(host.user,"custom.test")==Decision.ALLOW && mod.hasPermission(host.user,"custom.test"),"attachment grant");
            var workerCheck=CompletableFuture.supplyAsync(()->port.hasPermissionAsync(host.user,"custom.test")).get(2,TimeUnit.SECONDS);
            host.require(!workerCheck.isDone(),"defer async permission until server tick");
            var sourceA=mod.permissions((uuid,key)->key.equals("custom.test") ? Decision.DENY : Decision.UNSET);
            host.cycle(bridge);
            host.require(!workerCheck.get(1,TimeUnit.SECONDS),"recheck grants when executed");
            var workerGrant=port.hasPermissionAsync(host.user,"check.allowed");
            var sourceB=port.permissions((uuid,key)->key.equals("custom.test") ? Decision.ALLOW : Decision.UNSET);
            host.require(!mod.hasPermission(host.user,"custom.test"),"deny takes precedence");
            sourceA.close();
            host.require(mod.hasPermission(host.user,"custom.test"),"remove provider");
            sourceB.close();
            attachment.remove();
            host.cycle(bridge);
            host.require(workerGrant.get(1,TimeUnit.SECONDS),"resolve Forge permission on owner");
            host.require(!mod.hasPermission(host.user,"custom.test") && player.hasPermission("check.allowed"),"remove attachment");
            var recursive=mod.permissions((uuid,key)->key.equals("custom.loop") ? mod.explicitPermission(uuid,key) : Decision.UNSET);
            host.require(!mod.hasPermission(host.user,"custom.loop"),"recursive lookup fails closed");
            recursive.close();
            var delayed=new AtomicReference<CompletableFuture<Boolean>>();
            Bukkit.getScheduler().runTask(plugin,()->{
                delayed.set(port.hasPermissionAsync(host.user,"check.allowed"));
            });
            host.cycle(bridge);
            host.require(delayed.get()!=null && !delayed.get().isDone(),"scheduler cannot bypass the request tick boundary");
            host.cycle(bridge);
            host.require(delayed.get().get(1,TimeUnit.SECONDS),"queued by scheduler, delivered next tick");
            host.require(bridge.declaredPermissions().contains("soil.welcome") && bridge.pluginPermission(host.user,"soil.welcome"),"declared and enabled");
            var persistent=mod.permissions((id,name)->name.equals("soil.welcome") ? Decision.ALLOW : Decision.UNSET);
            player.addAttachment(plugin,"custom.leak",true);
            var requests=new ArrayList<CompletableFuture<byte[]>>();
            for(int i=0;i<1024;i++) requests.add(port.request("mod:soilcheck/echo",new byte[1]));
            host.require(port.request("mod:soilcheck/echo",source).isCompletedExceptionally(),"count limit");
            host.require(mod.hasPermissionAsync(host.user,"custom.test").isCompletedExceptionally(),"permission shares bounded queue");
            sub.close();
            host.require(requests.stream().allMatch(Future::isCancelled),"cancel pending queue");
            mod.listen("echo",(sender,data)->data);
            requests.clear();
            var retired=port.hasPermissionAsync(host.user,"custom.leak");
            for(int i=0;i<64;i++) {
                int n=65536-(i==0 ? "custom.leak".length()*2 : 0);
                requests.add(port.request("mod:soilcheck/echo",new byte[n]));
            }
            host.require(port.request("mod:soilcheck/echo",source).isCompletedExceptionally(),"byte limit");
            host.require(port.hasPermissionAsync(host.user,"custom.leak").isCompletedExceptionally(),"async checks share byte budget");
            var beforeStop=mod.request("plugin:soilwelcome/reply",new byte[0]);
            bridge.disablePlugin(plugin);
            host.require(beforeStop.isCancelled() && requests.stream().allMatch(Future::isCancelled),"disable cancels both directions");
            host.require(retired.isCancelled() && !bridge.pluginPermission(host.user,"soil.welcome"),"disabled owner blocks exported grant");
            persistent.close();
            host.require(!mod.hasPermission(host.user,"custom.leak"),"disable revokes permission");
            fails(IllegalStateException.class,port::channels);
            fails(IllegalStateException.class,port::permissionLinks);
            host.require(mod.channels().stream().noneMatch(c->c.address().startsWith("plugin:")),"retired channels disappear");
            fails(IllegalStateException.class,()->port.listen("late",(sender,data)->data));
            fails(NoSuchElementException.class,()->mod.call("plugin:soilwelcome/reply",source));
            bridge.enablePlugin(plugin);
            channelLifetime(host,bridge,mod,plugin);
            delegateLifetime(host,bridge,mod,plugin);
            var offline=mod.hasPermissionAsync(host.user,"check.allowed");
            bridge.quit(host.user);
            present.set(false);
            try {
                host.cycle(bridge);
                host.require(!offline.get(1,TimeUnit.SECONDS) && !mod.hasPermission(host.user,"check.allowed"),
                        "offline player does not reach a native resolver");
            } finally { present.set(true); }
            var next=Bukkit.getPlayer(host.user);
            host.require(next!=player && !player.isOnline() && mod.hasPermission(host.user,"check.allowed") &&
                    !mod.hasPermission(host.user,"case.original"),"fresh login does not inherit retired attachments");
            bridge.enablePlugin(plugin);
            exportOwnerLifetime(host,bridge,mod,plugin);
            host.require(bridge.pluginPermission(host.user,"soil.welcome"),"export is active before reentrant quit");
            var leave=mod.permissions((id,node)->{
                if (!node.equals("case.depart") && !node.equals("soil.welcome")) return Decision.UNSET;
                bridge.quit(id);
                Bukkit.getPlayer(id);
                return Decision.ALLOW;
            });
            boolean oldGrant=next.hasPermission("case.depart");
            var rebound=Bukkit.getPlayer(host.user);
            boolean exported=bridge.pluginPermission(host.user,"soil.welcome");
            var last=Bukkit.getPlayer(host.user);
            boolean wasSet=last.isPermissionSet("case.depart");
            leave.close();
            host.require(!oldGrant && !exported && !next.isOnline() && !rebound.isOnline() && rebound!=next
                    && Bukkit.getPlayer(host.user)!=rebound && mod.hasPermission(host.user,"check.allowed"),
                    "permission crossed a reconnect player="+oldGrant+" exported="+exported);
            host.require(!last.isOnline() && Bukkit.getPlayer(host.user)!=last && !wasSet,
                    "permission metadata crossed a reconnect set="+wasSet);
            mod.listenAsync("held",(s,v)->new CompletableFuture<>());
            List<CompletableFuture<byte[]>> held=new ArrayList<>();
            for (int i=0;i<64;i++) held.add(mod.request("mod:soilcheck/held",new byte[0]));
            for (int i=0;i<20;i++) host.cycle(bridge);
            host.require(held.stream().noneMatch(Future::isDone) &&
                    mod.request("mod:soilcheck/echo",source).isCompletedExceptionally(),"reserve space for outstanding replies");
            held.get(0).cancel(false);
            host.cycle(bridge);
            var shutdownCheck=mod.hasPermissionAsync(host.user,"custom.test");
            bridge.close();
            bridge.bus.resumeChannels();
            host.require(!bridge.bus.tryQuiesce() && mod.hasPermissionAsync(host.user,"check.allowed").isCompletedExceptionally(),
                    "rollback cannot reopen a closed bridge");
            host.require(shutdownCheck.isCancelled() && held.stream().allMatch(Future::isCancelled),"shutdown cancels pending permission and stages");
            host.require(!Soil.available(),"unbound");
            fails(IllegalStateException.class,()->Soil.mod("soilcheck"));
            host.require(mod.request("plugin:soilwelcome/reply",source).isCompletedExceptionally(),"no old port");
        } finally { bridge.close(); }
        System.out.println("PASS "+host.checks+" interop and permission checks plus expected rejections");
    }
}

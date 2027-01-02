package dev.soil.runtime;

import dev.soil.api.Soil;
import dev.soil.contract.Bridge.StackData;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.jar.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.permissions.PermissionRemovedExecutor;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginLoadOrder;
import org.bukkit.plugin.RegisteredListener;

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
    private static void injectorPhase(BridgeTest h,Path root) throws Exception {
        var dir=Files.createDirectory(root.resolve("injector-phase"));
        jar(dir,"vault",false,descriptor("Vault","load: STARTUP\n"));
        jar(dir,"lib",false,descriptor("CMILib",""));
        jar(dir,"cmi",false,descriptor("CMI","depend: [CMILib]\n"));
        String deps="depend: [Vault, CMI]\n";
        // A descriptor-only JAR has the same public identity but cannot match the verified binary.
        var path=jar(dir,"CMIEInjector",false,"name: CMIEInjector\nversion: '1.0.2.3'\n"+
                "main: com.Zrips.Injector\napi-version: '1.20'\nload: STARTUP\n"+deps);
        var copy=Descriptor.read(path);
        h.require(copy.early() && !copy.deferredInjector() && copy.meta().getLoad()==PluginLoadOrder.STARTUP &&
                copy.required().equals(Set.of("vault","cmi")) && copy.after().equals(copy.required()) &&
                copy.imports().equals(copy.required()),"an unverified injector keeps its declared phase and hard dependencies");
        jar(dir,"client",false,descriptor("InjectorClient","depend: [CMIEInjector]\n"));
        jar(dir,"late",false,descriptor("LateClient","load: POSTWORLD\n"+deps));
        h.require(!Descriptor.read(dir.resolve("late.jar")).deferredInjector(),"an ordinary late plugin has no economy prerequisite");
        var errors=new TreeMap<String,String>();
        var order=PluginGraph.resolve(dir,errors::put).stream().map(Descriptor::name).toList();
        h.require(order.equals(List.of("Vault","CMILib","CMI","LateClient")) &&
                errors.equals(Map.of("CMIEInjector","STARTUP requires POSTWORLD dependency cmi",
                        "InjectorClient","Missing dependency cmieinjector")),
                "only the verified injector may defer to POSTWORLD "+order+" "+errors);
    }
    private static void cmiSymbols(BridgeTest h,Path root) throws Exception {
        var dir=Files.createDirectory(root.resolve("cmi-symbols"));
        var candidate=Descriptor.read(jar(dir,"cmi",false,"name: CMI\nversion: '9.7.6.5'\n"+
                "main: com.Zrips.CMI.CMI\napi-version: '1.13'\ndepend: [CMILib]\n"));
        h.require(PluginLibraries.classPath(candidate).length==1,"no optional CMI driver by default");
        var sql=Files.createDirectories(root.resolve("soil-libs/cmi"));
        Files.writeString(sql.resolve("sqlite-jdbc-3.55.0.0.jar"),"not a driver");
        try {
            PluginLibraries.classPath(candidate);
            throw new AssertionError("an unverified CMI must not gain a private driver");
        } catch (IOException expected) {
            h.require(expected.getMessage().contains("CMI"),"explain rejected CMI database binding");
        }
        var unrelated=Descriptor.read(jar(dir,"other",false,descriptor("Other","")));
        h.require(PluginLibraries.classPath(unrelated).length==1,"unrelated plugins cannot import the CMI driver");
        byte[] unknown={1,2,3};
        h.require(CmiNms.adapt(candidate,CmiNms.BINDING,unknown)==unknown &&
                CmiNms.adapt(candidate,CmiNms.COMMANDS,unknown)==unknown && !CmiNms.target("com.Zrips.CMI.CMI"),
                "an unverified CMI class is never rewritten and the plugin entry point is out of scope");
        for (String type:List.of("com.Zrips.CMI.Modules.Display.CMIDisplay","com.Zrips.CMI.Modules.Packets.PacketInjector",
                "com.Zrips.CMI.Modules.Kits.KitsManager","com.Zrips.CMI.Modules.Chat.CMIChatBubble",
                "com.Zrips.CMI.Modules.TabList.TabListManager","com.Zrips.CMI.Modules.TabList.TabListHeaderFooterHandler"))
            h.require(CmiNms.target(type) && CmiNms.adapt(candidate,type,unknown)==unknown &&
                    !CmiNms.target(type+"$Other"),"exact binding and digest required for "+type);
        String version="com.Zrips.CMI.commands.list.version";
        h.require(!CmiNms.verifiedVersion(candidate,version,unknown) &&
                !CmiNms.verifiedVersion(candidate,version+"$Other",unknown) &&
                CmiNms.adapt(candidate,version,unknown)==unknown,
                "unknown version commands cannot opt into notice cancellation");
        String header="network.protocol.game.PacketPlayOutPlayerListHeaderFooter";
        h.require(CmiAccess.nativeType(header).equals("network.protocol.game.ClientboundTabListPacket") &&
                CmiAccess.nativeType(header+"Other").equals(header+"Other"),"exact tab list packet binding");
        h.require(CmiAccess.declaredField(String.class,"value").equals(String.class.getDeclaredField("value")) &&
                CmiAccess.method(List.class,"get",new Class<?>[]{int.class}).equals(List.class.getMethod("get",int.class)),
                "ordinary reflection retains its original owner and member");
        h.require(CmiNms.shared("com.Zrips.CMI.Containers.Snd") && !CmiNms.shared("com.Zrips.CMI.Containers.Snd2") &&
                !CmiNms.shared("com.Zrips.CMI.NBT.v1_20_R1"),"CMILib callback types are exact");
        var names=new CmiNms();
        String compound="net/minecraft/nbt/NBTTagCompound";
        h.require(names.mapMethodDesc("([L"+compound+";)Lnet/minecraft/nbt/NBTBase;")
                .equals("([Lnet/minecraft/nbt/CompoundTag;)Lnet/minecraft/nbt/Tag;") &&
                names.map("fixture/NBTTagCompound").equals("fixture/NBTTagCompound"),"1.20.1 NBT types, including arrays");
        h.require(names.mapMethodName(compound,"a","(Ljava/lang/String;I)V").equals("m_128405_") &&
                names.mapMethodName(compound,"a","(Ljava/lang/String;J)V").equals("m_128356_") &&
                names.mapMethodName(compound,"a","(I)V").equals("a") &&
                names.mapMethodName("fixture/NBTTagCompound","a","(Ljava/lang/String;I)V").equals("a"),
                "SRG mapping requires the exact owner and descriptor");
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
        var rejected=new ArrayList<Plugin>();
        runtime.registerEvent(PluginDisableEvent.class,new Listener(){},EventPriority.NORMAL,(listener,event)->{
            if (((PluginDisableEvent)event).getPlugin()!=provider) return;
            runtime.enablePlugin(dependent);
            attempts.add(dependent.isEnabled());
            try { runtime.registerEvent(InventoryClickEvent.class,listener,EventPriority.NORMAL,(l,e)->{},provider); }
            catch (IllegalPluginAccessException expected) { rejected.add(provider); }
        },provider);
        if (global) runtime.disablePlugins(); else runtime.disablePlugin(provider);
        h.require(rejected.equals(List.of(provider)),"a disabling plugin cannot publish new click listeners");
        h.require(attempts.equals(List.of(false)) && !dependent.isEnabled() && !provider.isEnabled(),
                "reentrant enable blocked during "+(global ? "global" : "dependency")+" disable");
        h.require(!runtime.labels().contains("soilspigot") &&
                Bukkit.getScheduler().getPendingTasks().stream().noneMatch(task->task.getOwner()==dependent),
                "disabled dependent has no commands or tasks");
    }
    private static final class CyclingEvent extends Event {
        static Runnable lookup,publish;
        static final HandlerList handlers=new HandlerList() {
            @Override public synchronized void register(RegisteredListener listener) {
                if (publish!=null) publish.run();
                super.register(listener);
            }
        };
        public static HandlerList getHandlerList() {
            if (lookup!=null) lookup.run();
            return handlers;
        }
        @Override public HandlerList getHandlers() { return handlers; }
    }
    private static void registrationCycles(BridgeTest h,PluginRuntime runtime,Plugin plugin) {
        var probe=new Listener() {
            @EventHandler public void click(InventoryClickEvent event) {}
            @EventHandler private void custom(CyclingEvent event) {}
        };
        EventExecutor fresh=(listener,event)->{};
        Runnable restart=()->{
            runtime.disablePlugin(plugin);
            runtime.enablePlugin(plugin);
            runtime.registerEvent(InventoryClickEvent.class,probe,EventPriority.NORMAL,fresh,plugin);
        };
        for (boolean batch:List.of(false,true)) for (boolean lookup:List.of(false,true)) {
            try {
                if (lookup) CyclingEvent.lookup=restart;
                else CyclingEvent.publish=restart;
                try {
                    if (batch) runtime.registerEvents(probe,plugin);
                    else runtime.registerEvent(CyclingEvent.class,probe,EventPriority.NORMAL,fresh,plugin);
                    throw new AssertionError("registration outlived a plugin restart");
                } catch (IllegalPluginAccessException expected) {
                    var remaining=Arrays.stream(InventoryClickEvent.getHandlerList().getRegisteredListeners())
                            .filter(entry->entry.getListener()==probe).map(RegisteredListener::getExecutor).toList();
                    h.require(plugin.isEnabled() && remaining.equals(List.of(fresh)) &&
                            CyclingEvent.handlers.getRegisteredListeners().length==0,
                            "only the fresh registration survives batch="+batch+" lookup="+lookup);
                }
            } finally {
                CyclingEvent.lookup=CyclingEvent.publish=null;
                HandlerList.unregisterAll(probe);
            }
        }
    }
    private static void dispatchCycles(BridgeTest h,PluginRuntime runtime,Plugin owner,Plugin other) {
        var player=Objects.requireNonNull(Bukkit.getPlayer(h.user));
        var from=player.getLocation();
        var inventory=player.getInventory();
        var block=player.getWorld().getBlockAt(1,70,-5);
        var item=PluginAccess.proxy(org.bukkit.entity.Item.class,"pickup",(proxy,method,args)->{throw new AssertionError(method);});
        for (var event:List.<Event>of(new PlayerItemHeldEvent(player,0,1),
                new PlayerMoveEvent(player,from,from.clone().add(1,0,0)),
                new InventoryMoveItemEvent(inventory,new ItemStack(Material.STONE),inventory,true),
                new InventoryPickupItemEvent(inventory,item),
                new PlayerBucketFillEvent(player,block,block,org.bukkit.block.BlockFace.UP,Material.BUCKET,
                        new ItemStack(Material.WATER_BUCKET),org.bukkit.inventory.EquipmentSlot.HAND))) {
            var calls=new ArrayList<String>();
            var early=new Listener(){};
            var late=new Listener(){};
            var tail=new Listener(){};
            var list=event.getHandlers();
            try {
                runtime.registerEvent(event.getClass(),late,EventPriority.HIGH,(l,e)->calls.add("late"),owner);
                var saved=Arrays.stream(list.getRegisteredListeners()).filter(r->r.getListener()==late).findFirst().orElseThrow();
                runtime.registerEvent(event.getClass(),early,EventPriority.LOWEST,(l,e)->{
                    list.unregister(early);
                    runtime.disablePlugin(owner);
                    runtime.enablePlugin(owner);
                    list.register(saved); // Reinstall the exact RegisteredListener from the dispatch snapshot.
                },other);
                runtime.registerEvent(event.getClass(),tail,EventPriority.MONITOR,(l,e)->calls.add("tail"),other);
                h.require(runtime.dispatchEvent(event) && owner.isEnabled() && calls.equals(List.of("tail")),
                        "a restarted listener skips the current "+event.getEventName()+" without skipping other owners");
                calls.clear();
                h.require(runtime.dispatchEvent(event) && calls.equals(List.of("late","tail")),
                        "the reinstalled listener receives the next "+event.getEventName());
            } finally {
                list.unregister(early);
                list.unregister(late);
                list.unregister(tail);
            }
        }
    }
    private static void listenerCleanup(BridgeTest h,PluginRuntime runtime,Plugin owner,Plugin other) {
        var unrelated=new HandlerList() {
            boolean unavailable;
            @Override public RegisteredListener[] getRegisteredListeners() {
                if (unavailable) throw new IllegalStateException("intentional unrelated list read failure");
                return super.getRegisteredListeners();
            }
        };
        var broken=new HandlerList() {
            Plugin reject;
            boolean rejected,retain;
            @Override public synchronized void unregister(RegisteredListener listener) {
                if (!retain || listener.getPlugin()!=reject) super.unregister(listener);
            }
            @Override public synchronized void unregister(Plugin plugin) {
                if (reject!=null && plugin==reject) {
                    rejected=true;
                    throw new IllegalStateException("intentional listener cleanup failure");
                }
                super.unregister(plugin);
            }
        };
        // Bukkit visits lists in creation order. Both owners deliberately share the same listener.
        var lists=List.of(broken,new HandlerList());
        var probe=new Listener(){};
        EventExecutor noop=(l,e)->{};
        var keep=new RegisteredListener(probe,noop,EventPriority.NORMAL,other,false);
        var entries=List.of(new RegisteredListener(probe,noop,EventPriority.LOW,owner,false),keep,
                new RegisteredListener(probe,noop,EventPriority.HIGH,owner,false));
        try {
            for (var list:lists) list.registerAll(entries);
            broken.reject=owner;
            runtime.disablePlugin(owner);
            h.require(broken.rejected && !owner.isEnabled() && other.isEnabled(),"owner cleanup reached the failing list");
            for (var list:lists) {
                var remaining=list.getRegisteredListeners();
                h.require(remaining.length==1 && remaining[0]==keep,
                        "only the other owner's listener survives in the "+(list==broken ? "failing" : "following")+" list");
            }
            runtime.enablePlugin(owner);
            h.require(owner.isEnabled(),"restart after owner-specific listener recovery");
            broken.register(entries.get(0));
            broken.retain=true;
            runtime.disablePlugin(owner);
            runtime.enablePlugin(owner);
            h.require(!owner.isEnabled() && other.isEnabled() && broken.getRegisteredListeners().length==2,
                    "block restart while a previous listener remains registered");
            broken.retain=false;
            runtime.enablePlugin(owner);
            var remaining=broken.getRegisteredListeners();
            h.require(owner.isEnabled() && remaining.length==1 && remaining[0]==keep,
                    "retry listener cleanup before enabling the same owner");
            broken.reject=null;
            unrelated.unavailable=true;
            runtime.disablePlugin(owner);
            runtime.enablePlugin(owner);
            h.require(owner.isEnabled(),"unreadable unrelated list must not prevent restart");
        } finally {
            unrelated.unavailable=false;
            broken.reject=null;
            for (var list:lists) list.unregister(probe);
            runtime.enablePlugin(owner);
        }
        h.require(owner.isEnabled(),"owner can restart after listener cleanup");
    }
    private static void disablingListenerCannotCancelOpen(BridgeTest h,PluginRuntime runtime,Plugin stopping,Plugin owner)
            throws Exception {
        var player=Objects.requireNonNull(Bukkit.getPlayer(h.user));
        var top=PluginAccess.call(owner,()->Bukkit.createInventory(null,9));
        var probe=new Listener(){};
        var calls=new ArrayList<String>();
        var opened=new ArrayList<InventoryView>();
        int opens=h.menuOpens;
        try {
            runtime.registerEvent(InventoryOpenEvent.class,probe,EventPriority.NORMAL,(l,e)->{
                var event=(InventoryOpenEvent)e;
                if (event.getInventory()!=top) return;
                calls.add("stopping");
                event.setCancelled(true);
            },stopping);
            runtime.registerEvent(InventoryOpenEvent.class,probe,EventPriority.MONITOR,(l,e)->{
                if (((InventoryOpenEvent)e).getInventory()==top) calls.add("owner");
            },owner);
            runtime.registerEvent(PluginDisableEvent.class,probe,EventPriority.NORMAL,(l,e)->{
                if (((PluginDisableEvent)e).getPlugin()==stopping) opened.add(player.openInventory(top));
            },owner);
            runtime.disablePlugin(stopping);
            h.require(!stopping.isEnabled() && owner.isEnabled() && calls.equals(List.of("owner")),
                    "only the active plugin sees the new window during disable: "+calls);
            h.require(opened.size()==1 && opened.get(0)!=null && opened.get(0).getTopInventory()==top &&
                    h.window!=null && h.menuOpens==opens+1,"the active plugin opens its window exactly once");
        } finally {
            HandlerList.unregisterAll(probe);
            if (h.window!=null) player.closeInventory();
            runtime.enablePlugin(stopping);
        }
    }
    private static void permissionSubscribers(BridgeTest h,Plugin owner) throws Exception {
        var manager=Bukkit.getPluginManager();
        var player=Objects.requireNonNull(Bukkit.getPlayer(h.user));
        String node="lifecycle.subscriber";
        var grant=new Permission(node,PermissionDefault.TRUE);
        class Subscriber extends PermissibleBase {
            boolean active;
            int failures;
            Subscriber() { super(null); }
            @Override public void recalculatePermissions() {
                // Let the base constructor subscribe this non-operator normally.
                if (!active) { super.recalculatePermissions();return; }
                failures++;
                throw new RuntimeException("intentional permission subscriber failure");
            }
        }
        // Two failures expose a catch around the entire loop regardless of set order.
        var subscribers=List.of(new Subscriber(),new Subscriber());
        try {
            h.require(manager.getDefaultPermSubscriptions(false).containsAll(subscribers) &&
                    !player.isPermissionSet(node) && !player.hasPermission(node),"default subscribers ready before grant");
            subscribers.forEach(s->s.active=true);
            PluginAccess.call(owner,()->{manager.addPermission(grant);return null;});
            h.require(subscribers.stream().allMatch(s->s.failures==1) && manager.getDefaultPermissions(false).contains(grant) &&
                    player.isPermissionSet(node) && player.hasPermission(node),"subscriber failures do not block a player's default grant");
            manager.removePermission(grant);
            h.require(subscribers.stream().allMatch(s->s.failures==2) && manager.getPermission(node)==null &&
                    !manager.getDefaultPermissions(false).contains(grant) && !player.isPermissionSet(node) && !player.hasPermission(node),
                    "subscriber failures do not block revocation of a cached default grant");
        } finally {
            subscribers.forEach(s->{s.active=false;s.clearPermissions();});
            if (manager.getPermission(node)==grant) manager.removePermission(grant);
        }
    }
    private static void reentrantSubscriber(BridgeTest h,Plugin owner) throws Exception {
        var manager=Bukkit.getPluginManager();
        var player=Objects.requireNonNull(Bukkit.getPlayer(h.user));
        String node="lifecycle.reentrant";
        var live=new Permission(node,PermissionDefault.TRUE);
        var subscriber=new PermissibleBase(null) {
            boolean request,inside,nested,returned;
            @Override public void recalculatePermissions() {
                if (inside) { nested=true;return; }
                super.recalculatePermissions();
                if (!request) return;
                request=false;
                inside=true;
                try { manager.recalculatePermissionDefaults(live);returned=true; }
                finally { inside=false; }
            }
        };
        try {
            subscriber.request=true;
            PluginAccess.call(owner,()->{manager.addPermission(live);return null;});
            h.require(subscriber.returned && !subscriber.nested && subscriber.isPermissionSet(node) &&
                    player.isPermissionSet(node) && player.hasPermission(node),"refresh does not reenter its active subscriber");
            manager.removePermission(live);
            h.require(!subscriber.isPermissionSet(node) && !player.isPermissionSet(node) && !player.hasPermission(node),
                    "a nested refresh request does not suppress later revocation");
        } finally {
            subscriber.clearPermissions();
            if (manager.getPermission(node)==live) manager.removePermission(live);
        }
    }
    private static void retiredSubscriber(BridgeTest h,PluginRuntime runtime,Plugin spigot,Plugin welcome) throws Exception {
        var manager=Bukkit.getPluginManager();
        var player=Objects.requireNonNull(Bukkit.getPlayer(h.user));
        var loader=spigot.getClass().getClassLoader();
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var wrongContext=new java.util.concurrent.atomic.AtomicBoolean();
        var subscriber=(Permissible)java.lang.reflect.Proxy.newProxyInstance(loader,new Class<?>[]{Permissible.class},
                (self,method,args)->switch (method.getName()) {
                    case "equals" -> self==args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    case "toString" -> "Spigot permission subscriber";
                    case "recalculatePermissions" -> {
                        if (Thread.currentThread().getContextClassLoader()!=loader) wrongContext.set(true);
                        calls.incrementAndGet();
                        yield null;
                    }
                    default -> throw new AssertionError(method);
                });
        String node="lifecycle.retired";
        var grant=new Permission(node,PermissionDefault.TRUE);
        try {
            PluginAccess.call(spigot,()->{
                manager.subscribeToDefaultPerms(false,subscriber);
                manager.subscribeToDefaultPerms(true,subscriber);
                manager.subscribeToPermission(node,subscriber);
                return null;
            });
            // The permission outlives its observer. Keep the observer strongly reachable throughout.
            PluginAccess.call(welcome,()->{manager.addPermission(grant);return null;});
            h.require(subscriber.getClass().getClassLoader()==loader && calls.get()>0 &&
                    manager.getDefaultPermSubscriptions(false).containsAll(List.of(subscriber,player)) &&
                    manager.getDefaultPermSubscriptions(true).contains(subscriber) &&
                    manager.getPermissionSubscriptions(node).containsAll(List.of(subscriber,player)),
                    "the plugin and player observe the same live permission");
            runtime.disablePlugin(spigot);
            int stopped=calls.get();
            // Delayed provider code may retain the original observer.
            manager.subscribeToPermission(node,subscriber);
            manager.subscribeToDefaultPerms(false,subscriber);
            h.require(!spigot.isEnabled() && !manager.getDefaultPermSubscriptions(false).contains(subscriber) &&
                    !manager.getDefaultPermSubscriptions(true).contains(subscriber) &&
                    !manager.getPermissionSubscriptions(node).contains(subscriber) &&
                    manager.getDefaultPermSubscriptions(false).contains(player) && manager.getPermissionSubscriptions(node).contains(player),
                    "disable removes only the plugin's default and named subscriptions");
            grant.setDefault(PermissionDefault.FALSE);
            h.require(!wrongContext.get(),"custom subscribers run under their defining plugin");
            h.require(calls.get()==stopped && !player.isPermissionSet(node) && !player.hasPermission(node),
                    "the retired observer receives no callbacks when the player loses the grant");
            grant.setDefault(PermissionDefault.TRUE);
            h.require(calls.get()==stopped && player.isPermissionSet(node) && player.hasPermission(node),
                    "the player still receives grants without the retired observer");
        } finally {
            manager.unsubscribeFromDefaultPerms(false,subscriber);
            manager.unsubscribeFromDefaultPerms(true,subscriber);
            manager.unsubscribeFromPermission(node,subscriber);
            if (manager.getPermission(node)==grant) manager.removePermission(grant);
            if (!spigot.isEnabled()) runtime.enablePlugin(spigot);
        }
    }
    private static Runnable dynamicPermissions(BridgeTest h,PluginRuntime runtime,Plugin spigot,Plugin welcome) throws Exception {
        var manager=Bukkit.getPluginManager();
        var player=Objects.requireNonNull(Bukkit.getPlayer(h.user));
        var command=Objects.requireNonNull(Bukkit.getPluginCommand("soiladmincheck"));
        String original=command.getPermission();
        String node="lifecycle.dynamic",shared="lifecycle.replaced";
        var resume=new CountDownLatch(1);
        // Keep the command and player alive while its permission provider restarts.
        command.setPermission(node);
        try {
            h.require(!player.isOp() && !player.hasPermission(node) && !runtime.allowed(h.user,false,"soiladmincheck"),
                    "non-operator starts without the dynamic permission");
            var first=PluginAccess.call(spigot,()->{
                var permission=new Permission(node,PermissionDefault.TRUE);
                manager.addPermission(permission);
                manager.addPermission(new Permission(shared,PermissionDefault.FALSE));
                return permission;
            });
            h.require(manager.getPermission(node)==first && manager.getDefaultPermissions(false).contains(first) &&
                    player.hasPermission(node) && runtime.allowed(h.user,false,"soiladmincheck"),
                    "dynamic default grants an online player another plugin's command");
            var serviceGrant=new Permission("lifecycle.service",PermissionDefault.TRUE);
            PluginAccess.call(welcome,()->{
                spigot.getClass().getMethod("declare",Permission.class).invoke(spigot,serviceGrant);
                return null;
            });
            h.require(manager.getPermission(serviceGrant.getName())==serviceGrant && player.hasPermission(serviceGrant.getName()),
                    "cross-plugin service registered its own default permission");
            String custom="lifecycle.custom";
            PluginAccess.call(spigot,()->{
                manager.addPermission(new Permission(custom,PermissionDefault.FALSE) {
                    @Override public String getName() {
                        if (!spigot.isEnabled()) throw new IllegalStateException("permission provider disabled");
                        return super.getName();
                    }
                });
                return null;
            });
            h.require(manager.getPermission(custom)!=null,"custom permission registered");
            var replacement=PluginAccess.call(welcome,()->{
                manager.removePermission(shared);
                var permission=new Permission(shared,PermissionDefault.TRUE);
                manager.addPermission(permission);
                return permission;
            });
            var transferred=PluginAccess.call(spigot,()->{
                var permission=new Permission("lifecycle.transferred",PermissionDefault.TRUE);
                manager.addPermission(permission);
                manager.removePermission(permission);
                return permission;
            });
            PluginAccess.call(welcome,()->{manager.addPermission(transferred);return null;});
            var late=new Permission("lifecycle.removal",PermissionDefault.TRUE);
            var removals=new PermissionRemovedExecutor() {
                final List<PermissionAttachment> calls=new ArrayList<>();
                boolean safe;
                public void attachmentRemoved(PermissionAttachment attachment) {
                    calls.add(attachment);
                    // Identity-map iteration is unordered. Always make the first removal fail.
                    if (calls.size()==1) throw new RuntimeException("intentional attachment callback failure");
                    boolean owned=PluginHelp.currentPlugin()==spigot;
                    try { manager.addPermission(late);safe=owned; }
                    catch (IllegalStateException rejected) { safe=true; }
                }
            };
            var grants=List.of("lifecycle.attached","lifecycle.other");
            command.setPermission(grants.get(0));
            h.require(!runtime.allowed(h.user,false,"soiladmincheck"),"command requires the new attachment");
            var attachments=PluginAccess.call(spigot,()->grants.stream().map(name->{
                var attachment=player.addAttachment(spigot,name,true);
                attachment.setRemovalCallback(removals);
                return attachment;
            }).toList());
            h.require(grants.stream().allMatch(name->player.hasPermission(name) &&
                    runtime.explicitPermission(h.user,name)==Soil.Decision.ALLOW) && runtime.allowed(h.user,false,"soiladmincheck"),
                    "both attachments are explicit grants and the first grants command access");
            String stale="lifecycle.previous-cycle";
            var region=Bukkit.getRegionScheduler();
            var world=player.getWorld();
            var entered=new CountDownLatch(1);
            var rejected=new CompletableFuture<Boolean>();
            Bukkit.getScheduler().runTaskAsynchronously(spigot,()->{
                try {
                    if (Bukkit.isPrimaryThread() || PluginHelp.currentPlugin()!=spigot)
                        throw new AssertionError("missing asynchronous plugin context");
                    entered.countDown();
                    if (!resume.await(2,TimeUnit.SECONDS)) throw new AssertionError("plugin restart timed out");
                    var permission=new Permission(stale,PermissionDefault.TRUE);
                    try { manager.addPermission(permission); rejected.complete(false);return; }
                    catch (IllegalStateException expected) {
                        try { region.run(spigot,world,0,0,t->manager.addPermission(permission));rejected.complete(false); }
                        catch (IllegalPluginAccessException stopped) { rejected.complete(true); }
                    }
                } catch (Throwable failure) { rejected.completeExceptionally(failure); }
            });
            h.cycle(runtime);
            h.require(entered.await(2,TimeUnit.SECONDS),"old asynchronous task entered before disable");
            PluginAccess.call(welcome,()->{
                runtime.disablePlugin(spigot);
                h.require(PluginHelp.currentPlugin()==welcome,"disable restores the calling plugin's context");
                return null;
            });
            h.require(removals.calls.size()==2 && removals.calls.containsAll(attachments) && removals.safe,
                    "each removal runs once and cannot register a permission under the caller's plugin");
            h.require(manager.getPermission(late.getName())==null && !manager.getDefaultPermissions(false).contains(late) &&
                    !manager.getDefaultPermissions(true).contains(late) && !player.hasPermission(late.getName()),
                    "a removal callback cannot leave a default grant behind");
            h.require(grants.stream().allMatch(name->!player.isPermissionSet(name) && !player.hasPermission(name) &&
                    runtime.explicitPermission(h.user,name)==Soil.Decision.UNSET) && !runtime.allowed(h.user,false,"soiladmincheck"),
                    "a throwing callback does not retain either attachment or command access");
            command.setPermission(node);
            h.require(!spigot.isEnabled() && Bukkit.getPluginCommand("soiladmincheck")==command &&
                    manager.getPermission(node)==null && !manager.getDefaultPermissions(false).contains(first) &&
                    !player.hasPermission(node) && !runtime.allowed(h.user,false,"soiladmincheck"),
                    "disable immediately revokes the dynamic default and command access");
            h.require(manager.getPermission(shared)==replacement && player.hasPermission(shared),
                    "disabling the first owner preserves another plugin's same-name replacement");
            h.require(manager.getPermission(serviceGrant.getName())==null && !player.hasPermission(serviceGrant.getName()),
                    "a service declaration belongs to the provider, not the calling plugin");
            h.require(manager.getPermission(custom)==null,"cleanup does not call a disabled permission provider");
            h.require(manager.getPermission(transferred.getName())==transferred && player.hasPermission(transferred.getName()),
                    "explicit removal transfers the very same object to its new owner");
            try {
                PluginAccess.call(spigot,()->{manager.addPermission(first);return null;});
                throw new AssertionError("disabled plugin registered a late permission");
            } catch (IllegalStateException expected) {
                h.require(manager.getPermission(node)==null && !player.hasPermission(node),"late declaration stayed revoked");
            }
            runtime.enablePlugin(spigot);
            h.require(spigot.isEnabled(),"dynamic permission provider restarted");
            resume.countDown();
            boolean oldRejected=rejected.get(2,TimeUnit.SECONDS);
            var submitted=new CountDownLatch(1);
            var fresh=new CompletableFuture<Boolean>();
            Bukkit.getAsyncScheduler().runNow(spigot,t->{
                region.run(spigot,world,0,0,task->fresh.complete(h.primary()));
                submitted.countDown();
            });
            h.require(submitted.await(2,TimeUnit.SECONDS),"a new worker can schedule a region callback after restart");
            h.cycle(runtime);
            h.require(fresh.getNow(false),"the new worker's region callback runs on the owner");
            h.require(oldRejected && manager.getPermission(stale)==null &&
                    manager.getDefaultPermissions(false).stream().noneMatch(p->p.getName().equals(stale)) &&
                    !player.hasPermission(stale),"a previous enable cycle's running task cannot leave a default grant");
            var second=PluginAccess.call(spigot,()->{
                var permission=new Permission(node,PermissionDefault.TRUE);
                manager.addPermission(permission);
                return permission;
            });
            h.require(manager.getPermission(node)==second && player.hasPermission(node) && runtime.allowed(h.user,false,"soiladmincheck"),
                    "restarted provider registers the same permission again");
            return ()->{
                h.require(removals.calls.size()==2,"later disable does not repeat attachment callbacks");
                h.require(manager.getPermission(node)==null && manager.getPermission(shared)==null &&
                    manager.getPermission(transferred.getName())==null && !player.hasPermission(transferred.getName()) &&
                    !player.hasPermission(node) && !player.hasPermission(shared),
                    "cascade retires the new registration and the replacement with their current owners");
            };
        } finally {
            resume.countDown();
            command.setPermission(original);
        }
    }
    private static Runnable disableWithMenu(BridgeTest h,PluginRuntime runtime,Plugin owner,Plugin dependent) throws Exception {
        var player=Objects.requireNonNull(Bukkit.getPlayer(h.user));
        var view=PluginAccess.call(owner,()->{
            var top=Bukkit.createInventory(null,9,"Save on disable");
            top.setItem(0,new ItemStack(Material.DIAMOND));
            return player.openInventory(top);
        });
        h.require(view!=null && h.window!=null,"owner opens a menu before hot disable");
        var top=view.getTopInventory();
        // A native action can close the container before its usual change notification.
        h.window.slots().set(0,new StackData("minecraft:diamond",5,""));
        var port=Soil.plugin(owner);
        port.listen("lifetime",(sender,data)->data);
        String route=port.address()+"/lifetime";
        var pending=port.requestForMenu(h.user,route,new byte[0]);
        h.require(!pending.isDone(),"an active window accepts a bound request");
        int closes=h.menuCloses,opens=h.menuOpens;
        var phases=new ArrayList<String>();
        // Welcome logs synchronously inside onDisable, after JavaPlugin clears isEnabled.
        var probe=new java.util.logging.Handler() {
            Throwable failure;
            boolean guarded;
            void observe(Runnable action) {
                try { action.run(); }
                catch (Throwable t) { if (failure==null) failure=t; }
            }
            void noNewWork() {
                h.require(BridgeTest.rejectsSession(()->Bukkit.createInventory(null,9)),
                        "disabling owner cannot create a menu");
                var refused=port.requestForMenu(h.user,route,new byte[0]);
                h.require(refused.isCompletedExceptionally() &&
                        refused.handle((v,t)->t instanceof IllegalStateException).join(),
                        "disabling owner cannot bind a new request");
                try { h.require(player.openInventory(top)==null,"disabling owner cannot reopen a menu"); }
                catch (IllegalStateException expected) {}
            }
            void save(String phase) {
                phases.add(phase);
                var saved=top.getContents();
                h.require(saved[0]==null && saved[1].getType()==Material.DIAMOND && saved[1].getAmount()==5 &&
                        top.getViewers().isEmpty(),"settled inventory can be saved in "+phase);
                noNewWork();
            }
            @Override public void publish(java.util.logging.LogRecord record) {
                if (record.getMessage().endsWith("WITNESS disable")) observe(()->{
                    h.require(!owner.isEnabled() && PluginHelp.currentPlugin()==owner,"inside the owner's onDisable");
                    save("onDisable");
                });
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        runtime.registerEvent(InventoryCloseEvent.class,new Listener(){},EventPriority.NORMAL,(listener,event)->probe.observe(()->{
            phases.add("close");
            var close=(InventoryCloseEvent)event;
            h.require(owner.isEnabled() && close.getView()==view && close.getInventory()==top &&
                    player.getOpenInventory()==view,"owner sees its live closing view");
            var finalStack=top.getItem(0);
            h.require(finalStack.getType()==Material.DIAMOND && finalStack.getAmount()==5,
                    "close callback sees the final native slots");
            top.setContents(new ItemStack[]{null,finalStack});
            probe.noNewWork();
        }),owner);
        runtime.registerEvent(PluginDisableEvent.class,new Listener(){},EventPriority.NORMAL,(listener,event)->probe.observe(()->{
            var stopping=((PluginDisableEvent)event).getPlugin();
            if (stopping==dependent) {
                // The cascade has already marked the owner, even if its window is still open.
                probe.noNewWork();
                probe.guarded=true;
            } else if (stopping==owner) probe.save("PluginDisableEvent");
        }),owner);
        owner.getLogger().addHandler(probe);
        try { disableCascade(h,runtime,owner,dependent,false); }
        finally { owner.getLogger().removeHandler(probe); }
        if (probe.failure!=null) throw new AssertionError("menu disable callback",probe.failure);
        h.require(probe.guarded && phases.equals(List.of("close","PluginDisableEvent","onDisable")) &&
                h.menuOpens==opens && h.menuCloses==closes+1 && h.window==null && pending.isCancelled(),
                "one close before saving, no replacement window or remaining request: "+phases);
        return ()->h.require(BridgeTest.rejectsSession(view::getTopInventory) &&
                BridgeTest.rejectsSession(top::getContents) && BridgeTest.rejectsSession(top::clear) &&
                BridgeTest.rejectsSession(()->player.openInventory(top)) && h.window==null,
                "old menu and view cannot revive across plugin enable cycles");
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
        String cmi="https://raw.githubusercontent.com/Zrips/CMI/master/";
        for (String file:List.of("Translations/Locale_ZH.yml","Settings/DeathMessages/Locale_EN.yml")) {
            for (var reply:List.of(Reply.COMPLETE,Reply.TIMEOUT,Reply.INTERRUPTED,Reply.SHORT)) {
                var source=new ItemDownload(reply);
                try (var in=CmiAccess.openDownload(source.url(cmi+file))) {
                    h.require(reply==Reply.COMPLETE && source.closed && Arrays.equals(in.readAllBytes(),source.bytes),
                            "CMI locale must be complete before exposing its stream "+file);
                } catch (IOException expected) {
                    h.require(reply!=Reply.COMPLETE && (!source.acquired || source.closed),"close failed CMI reply "+file);
                }
                h.require(source.connection.getConnectTimeout()==1000 && source.connection.getReadTimeout()==1500,
                        "bounded CMI locale fetch "+file);
            }
        }
        for (String other:List.of(ITEM_BASE+"items_CN.yml?source=other",ITEM_BASE+"other.yml",
                cmi+"Translations/Locale_EN.yml?other",cmi+"Translations/Locale_XX.yml",
                cmi+"Settings/DeathMessages/Locale_ZH.yml",cmi+"config.yml",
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
        var h=new BridgeTest(root) {
            PluginRuntime runtime;
            @Override public void closeMenu(UUID player,long token) {
                if (!menuActive(player,token)) throw new AssertionError("closing a stale menu");
                menuCloses++;
                var closing=window;
                window=null;
                runtime.menuClosed(player,token,List.copyOf(closing.slots()));
            }
        };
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
        injectorPhase(h,root);
        cmiSymbols(h,root);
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
        h.runtime=b;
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
            registrationCycles(h,b,spigot);
            dispatchCycles(h,b,spigot,welcome);
            listenerCleanup(h,b,spigot,welcome);
            disablingListenerCannotCancelOpen(h,b,spigot,welcome);
            permissionSubscribers(h,spigot);
            reentrantSubscriber(h,spigot);
            retiredSubscriber(h,b,spigot,welcome);
            var checkPermissions=dynamicPermissions(h,b,spigot,welcome);
            var checkRetired=disableWithMenu(h,b,welcome,spigot);
            checkPermissions.run();
            checkRetired.run();
            h.require(!world.hasMetadata("example") && !block.hasMetadata("example"),"metadata retired on disable");
            h.require(!boot.isEnabled() && !spigot.isEnabled() && !paper.isEnabled() && !welcome.isEnabled(),"disable required dependents");
            h.require(worker.awaitTermination(3,TimeUnit.SECONDS),"plugin-owned pool reclaimed");
            h.require(!b.labels().contains("soilhello") && !b.labels().contains("soilspigot"),"commands detached");
            b.enablePlugin(welcome);
            b.enablePlugin(spigot);
            h.require(welcome.isEnabled() && spigot.isEnabled(),"explicit enable works after dependency shutdown");
            checkRetired.run();
            h.require(PluginAccess.call(welcome,()->Bukkit.createInventory(null,9)).isEmpty(),
                    "a new inventory works in the next enable cycle");
            disableCascade(h,b,welcome,spigot,true);
            var nestedEnable=new java.util.concurrent.atomic.AtomicBoolean();
            var online=Objects.requireNonNull(Bukkit.getPlayer(h.user));
            var transientGrant=new Permission("lifecycle.failed",PermissionDefault.TRUE);
            welcome.getClass().getField("enableHook").set(welcome,(Runnable)()->{
                Bukkit.getPluginManager().addPermission(transientGrant);
                b.enablePlugin(spigot);
                nestedEnable.set(spigot.isEnabled() && b.labels().contains("soilspigot") &&
                        online.hasPermission(transientGrant.getName()));
                throw new IllegalStateException("intentional provider failure after nested enable");
            });
            b.enablePlugin(welcome);
            h.require(nestedEnable.get() && !welcome.isEnabled() && b.getPlugin("SoilWelcome")==null,
                    "provider failed after enabling its dependent");
            h.require(Bukkit.getPluginManager().getPermission(transientGrant.getName())==null &&
                    !online.hasPermission(transientGrant.getName()),"failed enable rolls back the dynamic default");
            h.require(!spigot.isEnabled() && !b.labels().contains("soilspigot") &&
                    Bukkit.getScheduler().getPendingTasks().stream().noneMatch(task->task.getOwner()==spigot),
                    "provider failure rolls back nested dependent, commands and tasks");
        } finally { b.close(); }
        System.out.println("PASS "+h.checks+" descriptor, bootstrap and lifecycle checks");
    }
}

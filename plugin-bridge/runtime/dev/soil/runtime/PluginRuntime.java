package dev.soil.runtime;

import com.destroystokyo.paper.event.server.*;
import dev.soil.contract.Bridge;
import dev.soil.api.Soil.Decision;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.*;
import org.bukkit.*;
import org.bukkit.command.PluginCommandYamlParser;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.*;
import org.bukkit.event.player.*;
import org.bukkit.event.server.*;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.plugin.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.StandardMessenger;
import net.kyori.adventure.text.Component;

/** Single instance per dedicated server. Public only at the class loader boundary. */
public final class PluginRuntime extends Events implements Bridge {
    private static final class Entry {
        final ExtensionLoader loader;
        final Descriptor info;
        JavaPlugin plugin;
        boolean loaded,failed,disabling,listenersPending;
        long enableCycle;
        Entry(ExtensionLoader loader) { this.loader=loader;this.info=loader.description; }
        boolean active() { return !disabling && !failed && plugin!=null && plugin.isEnabled(); }
    }
    private final List<Entry> entries=new ArrayList<>();
    private final Map<String,Set<Entry>> declaredBy=new TreeMap<>();
    private final Map<String,Entry> byName=new ConcurrentHashMap<>();
    private final List<String> failures=new ArrayList<>();
    PluginCommands commands;
    final SimpleServicesManager services=new SimpleServicesManager();
    final StandardMessenger messenger=new StandardMessenger();
    final Scheduler scheduler=new Scheduler();
    final Interconnect bus=new Interconnect(this);
    private final Pickups pickups=new Pickups();
    private EntityUses entityUses;
    private final HandActions hands=new HandActions();
    private final BridgeEvents events=new BridgeEvents();
    private final Set<String> queries=new HashSet<>();
    // Only active command callbacks are present. A changed attachment makes
    // the pre-event permission decision stale for that one player.
    private final Map<UUID,Boolean> filteringCommands=new HashMap<>();
    Host host;
    GameApi api;
    private boolean initialized,online;
    private volatile boolean authRequired;
    private volatile Authentication auth;
    @Override public boolean loginProtection() { return authRequired; }
    boolean authReader() { return auth!=null && auth.reader(); }
    @Override public boolean locked(UUID id) {
        var gate=auth;
        return authRequired && (closed || gate==null || gate.locked(id));
    }
    @Override void beforeListeners(org.bukkit.event.Event event) {
        var gate=auth;
        if (gate!=null) gate.event(event);
    }
    boolean mayExecute(org.bukkit.command.CommandSender sender,String label) {
        if (!(sender instanceof Player player)) return true;
        UUID id=player.getUniqueId();
        return api.current(id)==player && (!locked(id) || (auth!=null && auth.command(label)));
    }
    @Override public boolean movementListener() { return listening(PlayerMoveEvent.getHandlerList()); }
    @Override public Position moving(UUID id,Position from,Position to) {
        return moving(id,from,to,()->true);
    }
    @Override public Position moving(UUID id,Position from,Position to,BooleanSupplier current) {
        owner();
        Player player=api.current(id);
        if (player==null || closed || locked(id) || handlingMoves.containsKey(id)) return from;
        if (!movementListener()) return null;
        var session=beginAction(handlingMoves,id,player);
        if (session==null) return from;
        try {
            BooleanSupplier live=()->current.getAsBoolean() && session.getAsBoolean();
            var event=new PlayerMoveEvent(player,api.location(from),api.location(to));
            var changed=movementTarget(event,live);
            if (changed==null) return from;
            if (changed.equals(to)) return null;
            return changed.validDestination() ? changed : from;
        } finally { handlingMoves.remove(id); }
    }
    Position movementTarget(PlayerMoveEvent event,BooleanSupplier live) {
        if (!dispatchEvent(event,live) || !live.getAsBoolean() || event.isCancelled()) return null;
        var destination=event.getTo();
        if (destination==null) return null;
        Position changed;
        try { changed=api.position(destination); }
        catch (Throwable invalid) { PluginAccess.fatal(invalid);return null; }
        // A plugin-supplied Location can change the event or retire this login while being read.
        return live.getAsBoolean() && !event.isCancelled() && event.getTo()==destination ? changed : null;
    }
    private volatile boolean closed;
    final ChatEvents chat=new ChatEvents(this);
    private volatile boolean primaryChat;
    @Override public boolean primaryChat() { return primaryChat; }
    boolean dirty=true;
    private long tickStart;
    @Override boolean primary() { return host!=null && host.primary(); }
    private void reject(String name,String reason) {
        String message=name+": "+reason.replaceAll("[\\p{Cntrl}]+"," ");
        failures.add(message);
        PluginAccess.LOG.warning("Skipped "+message);
    }
    @Override public void start(Host server) throws Exception {
        if (initialized || closed) throw new IllegalStateException("Runtime already started");
        host=Objects.requireNonNull(server);
        owner();
        initialized=true;
        Path dir=host.root().resolve("plugins");
        Files.createDirectories(dir);
        if (!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("Invalid plugins folder");
        api=new GameApi(this);
        entityUses=new EntityUses(api);
        Bukkit.setServer(api.server);
        api.initialize();
        bus.open();
        Map<String,ExtensionLoader> imports=new LinkedHashMap<>();
        authRequired=PluginLibraries.required(server.root());
        for (var d:PluginGraph.resolve(dir,this::reject,()->authRequired=true)) {
            try {
                var loader=new ExtensionLoader(d,api,dir.resolve(d.name()));
                var e=new Entry(loader);
                entries.add(e);
                byName.put(d.key(),e);
                imports.put(d.key(),loader);
                for (var alias:d.aliases()) { byName.put(alias,e);imports.put(alias,loader); }
            } catch (Throwable t) {
                PluginAccess.fatal(t);
                reject(d.name(),PluginAccess.root(t).toString());
            }
        }
        if (authRequired && (byName.get("authme")==null || !byName.get("authme").info.key().equals("authme")))
            throw new IllegalStateException("Required AuthMe plugin or its pinned libraries are missing or invalid");
        for (var e:entries) e.loader.link(imports);
        for (var e:entries) {
            try {
                dependencies(e,false);
                openPermissions(e.loader);
                e.plugin=PluginAccess.call(e.loader,e.loader::create);
                PluginAccess.call(e.plugin,()->{ e.plugin.onLoad();return null; });
                e.loaded=true;
            } catch (Throwable t) { failed(e,"load",t); }
        }
        var extra=PermissionExports.read(server.root().resolve("config/soil-plugin-nodes.txt"));
        for (var e:entries) if (!e.failed && e.loaded) {
            for (var name:PermissionExports.known(e.info)) declare(e,name);
            for (var name:extra.getOrDefault(e.info.key(),Set.of())) declare(e,name);
            for (var p:e.info.meta().getPermissions()) declare(e,p.getName());
            var declarations=e.info.meta().getCommands();
            if (declarations!=null) for (var options:declarations.values()) {
                if (options!=null && options.get("permission") instanceof String permission)
                    for (var item:permission.split(";")) declare(e,item.trim());
            }
        }
        for (var e:entries) if (e.info.early()) enable(e);
        invalidateDependents();
    }
    private void declare(Entry e,String name) {
        if (!name.isBlank()) declaredBy.computeIfAbsent(Descriptor.key(name),key->new LinkedHashSet<>()).add(e);
    }
    private void dependencies(Entry e,boolean enabling) {
        for (String name:e.info.required()) {
            var dep=byName.get(name);
            if (dep==null || dep.failed || (e.info.after().contains(name) &&
                    (!dep.loaded || (enabling && !dep.plugin.isEnabled()))))
                throw new IllegalStateException("Dependency unavailable: "+name);
        }
    }
    private void invalidateDependents() {
        boolean changed;
        do {
            changed=false;
            for (var e:entries) if (!e.failed && e.loaded) {
                for (String target:e.info.required()) {
                    var dep=byName.get(target);
                    if (dep!=null && !dep.failed) continue;
                    failed(e,"dependency",new IllegalStateException("Dependency failed: "+target));
                    changed=true;
                    break;
                }
            }
        } while (changed);
    }
    @Override public void ready() {
        owner();
        if (closed || online) return;
        for(var e:entries) if (!e.info.early()) enable(e);
        invalidateDependents();
        if (authRequired) {
            if (!isPluginEnabled("AuthMe")) throw new IllegalStateException("Required AuthMe plugin failed to enable");
            var plugin=getPlugin("AuthMe");
            try { auth=PluginAccess.call(plugin,()->new Authentication(this,plugin)); }
            catch (Exception e) { throw new IllegalStateException("AuthMe initialization failed",PluginAccess.root(e)); }
        }
        primaryChat=isPluginEnabled("EssentialsChat");
        for (var world:api.worlds()) callEvent(new WorldLoadEvent(world));
        online=true;
        callEvent(new ServerLoadEvent(ServerLoadEvent.LoadType.STARTUP));
        syncCommands();
        PluginAccess.LOG.info(status().get(0));
        for (var e:entries) if (e.loader.translations!=null && e.plugin!=null && e.plugin.isEnabled()) {
            try { PluginAccess.call(e.plugin,()->{ e.loader.translations.ready(); return null; }); }
            catch (Exception ex) { PluginAccess.error("Scheduling LuckPerms translations",ex); }
        }
    }
    private void failed(Entry e,String phase,Throwable t) {
        PluginAccess.error(e.info.name()+" "+phase,t);
        e.failed=true;
        reject(e.info.name(),phase+" failed: "+PluginAccess.root(t));
        // onEnable can start dependents before it throws, even after server startup.
        disableCascade(e);
    }
    private void enable(Entry e) {
        if (e.failed || !e.loaded || e.plugin.isEnabled() || e.disabling || closed) return;
        for (String name:e.info.required()) {
            var dep=byName.get(name);
            if (dep!=null && dep.disabling) return;
        }
        JavaPlugin p=e.plugin;
        if (e.listenersPending) {
            e.disabling=true;
            try { cleanup(e,"listeners",()->removeListeners(e,p)); }
            finally { e.disabling=false; }
            if (e.listenersPending) return;
        }
        try (var ignored=scheduler.enteringEnable(p)) {
            dependencies(e,true);
            // Enabling the economy after CMI loaded can acknowledge a deposit without changing either balance.
            if (e.info.deferredInjector() && !byName.get("cmi").loader.cmiEconomyReady()) {
                e.failed=true;
                reject(e.info.name(),"CMI economy unavailable. Set Economy.Enabled to true in plugins/CMI/config.yml before startup and restart");
                return;
            }
            openPermissions(e.loader);
            PluginAccess.call(p,()->{
                for (var permission:p.getDescription().getPermissions()) addPermission(e.loader,permission);
                commands.registerAll(p.getName(),PluginCommandYamlParser.parse(p));
                e.loader.executors.open();
                if (e.loader.translations!=null) e.loader.translations.open();
                scheduler.enable(p);
                p.setEnabled(true);
                return null;
            });
            if (!p.isEnabled()) { failed(e,"enable",new IllegalStateException("Plugin disabled itself"));return; }
            callEvent(new PluginEnableEvent(p));
            PluginAccess.LOG.info("Enabled "+p.getDescription().getFullName());
        } catch (Throwable t) { failed(e,"enable",t); }
    }
    private void cleanup(Entry e,String phase,Runnable action) {
        try { action.run(); }
        catch(Throwable t) { PluginAccess.error(e.info.name()+" cleanup "+phase,t); }
    }
    private void removeListeners(Entry e,Plugin owner) {
        // A custom HandlerList can interrupt unregisterAll before it reaches later events.
        e.listenersPending=true;
        boolean pending=false,unreadable=false;
        for (var list:HandlerList.getHandlerLists()) {
            try {
                list.unregister(owner);
                if (list.getClass()==HandlerList.class) continue;
            } catch (Throwable t) { PluginAccess.error(e.info.name()+" cleanup listener list",t); }
            try {
                for (var listener:list.getRegisteredListeners()) if (listener.getPlugin()==owner)
                    cleanup(e,"listener",()->list.unregister(listener));
                for (var listener:list.getRegisteredListeners()) if (listener.getPlugin()==owner) pending=true;
            } catch (Throwable t) {
                PluginAccess.error(e.info.name()+" checking listener cleanup",t);
                unreadable=true;
            }
        }
        // The static owner lookup reads the registration slots even if a custom list's getter failed.
        if (unreadable && !pending) pending=HandlerList.getRegisteredListeners(owner).stream().anyMatch(r->r.getPlugin()==owner);
        e.listenersPending=pending;
        if (pending) PluginAccess.LOG.warning("Cannot re-enable "+e.info.name()+" until listener cleanup succeeds");
    }
    private void disable(List<Entry> group) {
        // A later disable callback must not restart a dependent we already stopped.
        // Nested requests leave entries owned by the outer cascade alone.
        var pending=group.stream().filter(e->!e.disabling && (e.plugin!=null || e.failed)).toList();
        pending.forEach(e->e.disabling=true);
        try {
            for (int i=pending.size()-1;i>=0;--i) disableEntry(pending.get(i));
        } finally { pending.forEach(e->e.disabling=false); }
    }
    private void disableEntry(Entry e) {
        // The loader sees JavaPlugin before its constructor returns. Use a partial
        // instance only to revoke registrations, never to invoke lifecycle hooks.
        JavaPlugin p=e.plugin!=null ? e.plugin : e.loader.getPlugin();
        if (p!=null) scheduler.disable(p);
        if (e.loader.translations!=null) cleanup(e,"translation downloads",e.loader.translations::stop);
        try {
            // The cascade has already frozen new work. Close while listeners
            // can still settle items, then let onDisable save the final contents.
            if (p!=null) cleanup(e,"menus",()->api.menus.disable(p));
            if (e.plugin!=null && p.isEnabled()) {
                callEvent(new PluginDisableEvent(p));
                try { PluginAccess.call(p,()->{p.setEnabled(false);return null;}); }
                catch(Throwable t) { PluginAccess.error(p.getName()+" disable",t); }
            }
        } finally { e.enableCycle=nextEnableCycle(); }
        cleanup(e,"executor services",e.loader.executors::stop);
        cleanup(e,"permissions",()->closePermissions(e.loader));
        if (p==null) return;
        cleanup(e,"channels",()->bus.disable(p));
        cleanup(e,"listeners",()->removeListeners(e,p));
        cleanup(e,"commands",()->commands.remove(p));
        cleanup(e,"help",()->api.help.remove(p));
        cleanup(e,"services",()->services.unregisterAll(p));
        cleanup(e,"channels",()->{
            messenger.unregisterIncomingPluginChannel(p);
            messenger.unregisterOutgoingPluginChannel(p);
        });
        cleanup(e,"attachments",()->api.detach(p));
    }
    private Entry entry(Plugin p) {
        Entry e=byName.get(Descriptor.key(p.getName()));
        if (e==null || e.plugin!=p) throw new IllegalArgumentException("Unmanaged plugin");
        return e;
    }
    public void enablePlugin(Plugin p) { owner();enable(entry(p)); }
    public void disablePlugin(Plugin p) { owner();disableCascade(entry(p)); }
    private void disableCascade(Entry target) {
        Set<Entry> affected=new HashSet<>();
        affected.add(target);
        boolean changed;
        do {
            changed=false;
            for (var e:entries) {
                if (affected.contains(e) || e.plugin==null || !e.plugin.isEnabled()) continue;
                if (e.info.required().stream().map(byName::get).anyMatch(affected::contains)) changed|=affected.add(e);
            }
        } while(changed);
        disable(entries.stream().filter(affected::contains).toList());
    }
    public void disablePlugins() {
        owner();
        disable(entries);
    }
    public Plugin getPlugin(String name) {
        var e=byName.get(Descriptor.key(name));
        return e==null || e.failed ? null : e.plugin;
    }
    public Plugin[] getPlugins() {
        return entries.stream().filter(e->!e.failed && e.plugin!=null).map(e->e.plugin).toArray(Plugin[]::new);
    }
    public boolean isPluginEnabled(Plugin p) { return p!=null && p.isEnabled() && getPlugin(p.getName())==p; }
    public boolean isPluginEnabled(String name) { return isPluginEnabled(getPlugin(name)); }
    public boolean isTransitiveDependency(PluginMeta plugin,PluginMeta dependency) {
        var queue=new ArrayDeque<String>();
        var seen=new HashSet<String>();
        queue.add(Descriptor.key(plugin.getName()));
        var wanted=byName.get(Descriptor.key(dependency.getName()));
        if (wanted==null) return false;
        while (!queue.isEmpty()) {
            var key=queue.remove();
            if (!seen.add(key)) continue;
            var e=byName.get(key);
            if (e==null) continue;
            for(var name:e.info.imports()) {
                if (byName.get(name)==wanted) return true;
                queue.add(name);
            }
        }
        return false;
    }
    @Override public void tagsUpdated() {
        owner();
        if (online && !closed) api.tags.reload();
    }
    @Override public boolean channelsIdle() { owner();return online && !closed && bus.channelsIdle(); }
    @Override public String shutdownBlocker() {
        owner();
        if (!online || closed) return "unavailable";
        return bus.channelsIdle() ? scheduler.shutdownBlocker() : "channels";
    }
    @Override public boolean tryQuiesce() {
        owner();
        if (!online || closed || !bus.channelsIdle() || !scheduler.tryQuiesce()) return false;
        boolean ready=false;
        try {
            ready=bus.tryQuiesce();
            return ready;
        } finally {
            if (!ready) scheduler.resume();
        }
    }
    @Override public void resumeChannels() {
        owner();
        if (closed) return;
        bus.resumeChannels();
        scheduler.resume();
    }
    @Override public void tick(boolean start) {
        owner();
        if (!online || closed) return;
        if (start) {
            tickStart=System.nanoTime();
            // Close the request batch before any plugin work for this tick.
            int pending=bus.beginTick();
            scheduler.heartbeat();
            bus.drain(pending);
            api.flush();
            if (listening(ServerTickStartEvent.getHandlerList())) callEvent(new ServerTickStartEvent(host.tick()));
        } else {
            if (listening(ServerTickEndEvent.getHandlerList())) {
                long elapsed=System.nanoTime()-tickStart;
                callEvent(new ServerTickEndEvent(host.tick(),elapsed/1_000_000d,50_000_000L-elapsed));
            }
            if (host.tick()%20==0) commands.prune();
            syncCommands();
        }
    }
    private void syncCommands() {
        if (!dirty) return;
        var names=labels();
        dirty=false;
        host.commands(names);
    }
    @Override public Set<String> labels() { return commands.labels(); }
    @Override public List<String> status() {
        var good=entries.stream().filter(e->!e.failed && e.plugin!=null && e.plugin.isEnabled())
                .map(e->e.info.name()+" "+e.info.meta().getVersion()).toList();
        var result=new ArrayList<String>();
        result.add("Soil plugins "+RuntimeInfo.VERSION+" | enabled="+good.size()+" failed="+failures.size()+
                (good.isEmpty()?"":" | "+String.join(", ",good)));
        result.addAll(failures);
        return List.copyOf(result);
    }
    // Deliberately separate from PluginManager.callEvent: a plugin can fire
    // the same Bukkit class itself, without a corresponding game action.
    boolean forward(org.bukkit.event.Event event) {
        return forward(event,null);
    }
    boolean forward(org.bukkit.event.Event event,BooleanSupplier live) {
        boolean success=dispatchEvent(event,live);
        events.completed(event,success,host.tick());
        return success;
    }
    List<String> diagnostics(String[] args) {
        owner();
        if (args.length==0) return status();
        if (args.length==1 && args[0].equalsIgnoreCase("channels")) return bus.status();
        if (args.length==1 && args[0].equalsIgnoreCase("chunks")) return List.of(host.chunkStatus());
        if (args[0].equalsIgnoreCase("events")) {
            if (args.length==1) return events.lines(false);
            if (args.length==2 && args[1].equalsIgnoreCase("json")) return events.lines(true);
            return List.of("Usage: /soilplugins events [json]");
        }
        if (args[0].equalsIgnoreCase("nodes")) {
            String prefix=args.length<2 || args[1].equals("*") ? "" : Descriptor.key(args[1]);
            if (args.length>3 || !prefix.matches("[a-z0-9_.:/-]{0,256}") ||
                    (args.length==3 && !args[2].matches("[1-9][0-9]{0,5}")))
                return List.of("Usage: /soilplugins nodes [prefix | *] [page]");
            int page=args.length==3 ? Integer.parseInt(args[2]) : 1;
            var matches=host.permissionLinks().stream().filter(link->link.plugin().startsWith(prefix) ||
                    Descriptor.key(link.forge()).startsWith(prefix)).toList();
            int pages=Math.max(1,(matches.size()+11)/12);
            if (page>pages) return List.of("Soil nodes page out of range: 1-"+pages);
            var lines=new ArrayList<String>();
            lines.add("Soil nodes="+matches.size()+" page="+page+"/"+pages+" handler="+host.permissionHandler());
            for (int i=(page-1)*12;i<Math.min(matches.size(),page*12);i++) {
                var link=matches.get(i);
                lines.add("  "+link.kind()+" plugin="+link.plugin()+" forge="+link.forge());
            }
            return List.copyOf(lines);
        }
        if (args.length==3 && args[0].equalsIgnoreCase("permission") &&
                args[1].matches("[A-Za-z0-9_]{1,16}") && args[2].matches("[A-Za-z0-9_*.:/-]{1,256}")) {
            var player=Bukkit.getPlayerExact(args[1]);
            if (player==null) return List.of("Player is offline: "+args[1]);
            var name=Descriptor.key(args[2]);
            var key=host.permissionName(name);
            var id=player.getUniqueId();
            return List.of("Soil permission "+player.getName()+" "+name+" effective="+player.hasPermission(name)+
                    " explicit="+explicitPermission(id,key)+" forge="+host.forgePermission(id,key),
                    "  plugin="+key+" target="+host.permissionTarget(key)+" handler="+host.permissionHandler());
        }
        return List.of("Usage: /soilplugins [channels | chunks | events [json] | nodes [prefix | *] [page] | permission <online player> <node>]");
    }
    @Override public boolean interestedInCommandSend() {
        return !closed && listening(PlayerCommandSendEvent.getHandlerList());
    }
    @Override public boolean commandSession(UUID id) { return !closed && api.current(id)!=null; }
    @Override public boolean filteringCommands(UUID id) { return filteringCommands.containsKey(id); }
    void commandPermissionsChanged(UUID id) {
        if (id!=null && primary()) filteringCommands.replace(id,true);
    }
    private boolean loginCommand(String label) {
        return auth!=null && auth.command(label) && host.pluginRoot(label);
    }
    @Override public Set<String> visibleCommands(UUID id,Set<String> labels) {
        owner();
        var player=api.current(id);
        if (closed || player==null || filteringCommands(id)) return Set.of();
        boolean watching=interestedInCommandSend(),restricted=locked(id);
        if (!watching && !restricted) return labels;
        // Map keys support deletion by name, iterator and removeIf but do not
        // permit new roots or the restoration of another listener's removals.
        var visible=new LinkedHashMap<String,Boolean>();
        for (String label:labels)
            if (!restricted || loginCommand(label)) visible.put(label,Boolean.TRUE);
        if (!watching) return Set.copyOf(visible.keySet());
        filteringCommands.put(id,false);
        try {
            // A native op/deop can enter here before the next player snapshot.
            // Only refresh the wrapper that was already admitted above.
            if (api.player(id)!=player || !forward(new PlayerCommandSendEvent(player,visible.keySet())) ||
                    closed || api.current(id)!=player) return Set.of();
            commands.prune();
            if (dirty || filteringCommands.get(id)) {
                // Recheck only bridge-owned roots. Never add a grant that the
                // native graph or an earlier listener did not expose.
                visible.keySet().removeIf(label->host.pluginRoot(label) && !commands.allowed(player,label));
                if (closed || api.current(id)!=player) return Set.of();
            }
            // A listener may log the player out or replace a command. A
            // newly granted root can wait for the queued post-login send.
            if (locked(id)) visible.keySet().removeIf(label->!loginCommand(label));
            return Set.copyOf(visible.keySet());
        } finally { filteringCommands.remove(id); }
    }
    @Override public boolean allowed(UUID id,boolean admin,String label) {
        if (!primary() || closed || (id==null && !admin)) return false;
        var sender=id==null ? api.console() : api.player(id);
        return sender!=null && commands.allowed(sender,label);
    }
    @Override public boolean command(Sender source,String label,String[] args) {
        owner();
        if (closed || (source.player()==null && !source.admin())) return false;
        var sender=api.sender(source);
        return sender!=null && commands.execute(sender,label,args);
    }
    @Override public List<String> complete(Sender source,String label,String[] args) {
        owner();
        if (closed || (source.player()==null && !source.admin())) return List.of();
        var sender=api.sender(source);
        return sender==null ? List.of() : commands.complete(sender,label,args,null);
    }
    @Override public Set<String> declaredPermissions() {
        owner();
        var names=new TreeSet<String>();
        declaredBy.forEach((name,owners)->{
            if (owners.stream().anyMatch(e->e.loaded && !e.failed)) names.add(name);
        });
        return Collections.unmodifiableSet(names);
    }
    @Override public boolean pluginPermission(UUID id,String node) {
        owner();
        if (closed) return false;
        String key=Descriptor.key(node);
        var owners=declaredBy.get(key);
        if (owners!=null) for (var entry:owners) {
            if (!entry.active()) continue;
            // Permission providers can synchronously restart the declaring plugin.
            long cycle=entry.enableCycle;
            return api.pluginPermission(id,key) && !closed && entry.enableCycle==cycle && entry.active();
        }
        return false;
    }
    @Override public Decision explicitPermission(UUID id,String node) {
        owner();
        Objects.requireNonNull(id);
        String key=host.permissionName(Descriptor.key(node));
        String query=id+"/"+key;
        if (!queries.add(query)) return Decision.DENY;
        try {
            // Both spellings represent the same capability. Denying either spelling
            // must win even if the other one is allowed by an inherited group.
            var decision=singlePermission(id,key);
            if (decision==Decision.DENY) return decision;
            var nativeName=host.mappedPermission(key);
            if (nativeName==null) return decision;
            var mapped=singlePermission(id,nativeName);
            return mapped==Decision.UNSET ? decision : mapped;
        } finally { queries.remove(query); }
    }
    private Decision singlePermission(UUID id,String key) {
        var local=api.attachment(id,key);
        if (local==Decision.DENY) return local;
        var provider=bus.explicit(id,key);
        return provider==Decision.UNSET ? local : provider;
    }
    @Override public String preLogin(UUID id,String name,java.net.InetAddress address) {
        if (authRequired && (auth==null || !auth.ready())) return Messages.json(Component.text("Authentication unavailable"));
        if (!listening(AsyncPlayerPreLoginEvent.getHandlerList())) return null;
        var event=new AsyncPlayerPreLoginEvent(name,address,id,Profiles.create(id,name));
        callEvent(event);
        return event.getLoginResult()==AsyncPlayerPreLoginEvent.Result.ALLOWED ? null : Messages.json(event.kickMessage());
    }
    @Override public String login(UUID id,java.net.InetAddress address) {
        owner();
        var player=api.player(id);
        if (player==null) return Messages.json(Component.text("No player session"));
        var event=new PlayerLoginEvent(player,"",address);
        if (!api.entering(id)) return Messages.json(Component.text("Login already in progress"));
        try { callEvent(event); } finally { api.loginEventDone(id); }
        if (api.current(id)!=player || event.getResult()==PlayerLoginEvent.Result.ALLOWED) return null;
        api.retire(id);
        return Messages.json(event.kickMessage());
    }
    @Override public void joined(UUID id) {
        owner();
        Player player=api.joining(id);
        if (player==null) return;
        if (auth!=null) auth.entered(player);
        var event=new PlayerJoinEvent(player,(Component)null);
        callEvent(event);
        if (event.joinMessage()!=null) api.broadcast(event.joinMessage(),null);
    }
    private void retireActions(UUID id) {
        // Keep each slot occupied until its outer callback unwinds, even across a reconnect.
        handlingClicks.replace(id,false);
        handlingChanges.replace(id,false);
        handlingMoves.replace(id,false);
        var view=nativeChests.get(api.current(id));
        if (view!=null && view.phase!=ChestView.Phase.CLOSE) view.abort();
        hands.retire(id);
        pickups.retire(id);
        entityUses.retire(id);
    }
    @Override public void quit(UUID id) {
        owner();
        retireActions(id);
        if (api.abortLogin(id)) return;
        Player player=api.current(id);
        if (player==null) return;
        api.menus.leaving(player);
        try {
            // Return the native cursor and deliver one close while the old session is still identifiable.
            try { api.menus.retire(id); }
            catch (Throwable t) { PluginAccess.error("Menu close on player quit",t); }
            var event=new PlayerQuitEvent(player,(Component)null);
            callEvent(event);
            if (event.quitMessage()!=null) api.broadcast(event.quitMessage(),id);
        } finally {
            if (auth!=null) auth.left(player);
            api.retireAfterQuit(player);
        }
    }
    @Override public void changedWorld(UUID id,String from) {
        owner();
        retireActions(id);
        api.menus.retire(id);
        Player player=api.player(id);
        World old=api.world(from);
        if (player!=null && old!=null) callEvent(new PlayerChangedWorldEvent(player,old));
    }
    @Override public void respawn(UUID id) {
        owner();
        retireActions(id);
        api.menus.retire(id);
        Player player=api.player(id);
        if (player==null) return;
        var origin=player.getLocation();
        var event=new PlayerRespawnEvent(player,origin.clone(),false,false,PlayerRespawnEvent.RespawnReason.DEATH);
        callEvent(event);
        if (!origin.equals(event.getRespawnLocation())) player.teleport(event.getRespawnLocation());
    }
    @Override public boolean gameMode(UUID id,String mode) {
        owner();
        if (!listening(PlayerGameModeChangeEvent.getHandlerList())) return false;
        var player=api.current(id);
        if (player==null) return false;
        var event=new PlayerGameModeChangeEvent(player,GameMode.valueOf(mode.toUpperCase(Locale.ROOT)));
        callEvent(event);
        return event.isCancelled();
    }
    private final Map<Player,ChestView> nativeChests=new IdentityHashMap<>();
    @Override long listenerCycle(Plugin plugin) { return isPluginEnabled(plugin) ? menuCycle(plugin) : -1; }
    long menuCycle(Plugin plugin) {
        if (closed || plugin==null || !plugin.isEnabled()) return -1;
        var owner=entry(plugin);
        return owner.failed || owner.disabling ? -1 : owner.enableCycle;
    }
    boolean readableMenu(Plugin plugin,long cycle) {
        var e=byName.get(Descriptor.key(plugin.getName()));
        // JavaPlugin clears isEnabled before calling onDisable. This exception
        // covers existing inventories only, never a new window or bound request.
        return e!=null && e.plugin==plugin && e.loaded && !e.failed && e.enableCycle==cycle &&
                (e.disabling || !closed && plugin.isEnabled());
    }
    @Override public boolean menuClick(MenuClick click) { return api.menus.click(click); }
    @Override public boolean menuDrag(MenuDrag drag) { return api.menus.drag(drag); }
    @Override public List<StackData> menuInitial(UUID player,long token,List<StackData> beforeClose) {
        return api.menus.initial(player,token,beforeClose);
    }
    @Override public void menuChanged(UUID player,long token,List<StackData> contents) {
        api.menus.changed(player,token,contents);
    }
    @Override public void menuClosed(UUID player,long token,List<StackData> finalSlots) {
        api.menus.closed(player,token,finalSlots);
    }
    ChestView nativeChest(Player player) { owner();return nativeChests.get(player); }
    @Override public boolean interestedInChestOpen() {
        return online && !closed && listening(InventoryOpenEvent.getHandlerList());
    }
    @Override public boolean interestedInChestClick() {
        return online && !closed && listening(InventoryClickEvent.getHandlerList());
    }
    @Override public boolean interestedInChestDrag() {
        return online && !closed && listening(InventoryDragEvent.getHandlerList());
    }
    private boolean nativeAction(ClosedChest chest,ChestView.Phase phase,Predicate<ChestView> action) {
        owner();
        var player=api.current(chest.player());
        if (player==null || locked(chest.player()) || nativeChests.containsKey(player)) return false;
        var view=new ChestView(api,player,chest,phase);
        nativeChests.put(player,view);
        try { return action.test(view) && view.active(); }
        finally { nativeChests.remove(player);view.retire(); }
    }
    @Override public boolean chestOpening(ClosedChest chest) {
        owner();
        return !interestedInChestOpen() || nativeAction(chest,ChestView.Phase.OPEN,view->{
            var event=new InventoryOpenEvent(view);
            return forward(event,view::active) && !event.isCancelled();
        });
    }
    @Override public boolean chestClick(ClosedChest chest,MenuClick click) {
        owner();
        if (!chest.player().equals(click.player()) || chest.containerId()!=click.token() ||
                !chest.cursor().equals(click.cursor())) return false;
        return !interestedInChestClick() || nativeAction(chest,ChestView.Phase.ACTION,view->{
            var event=MenuClicks.event(view,click);
            return event!=null && forward(event,view::active) && !event.isCancelled();
        });
    }
    @Override public boolean chestDrag(ClosedChest chest,MenuDrag drag) {
        owner();
        if (!chest.player().equals(drag.player()) || chest.containerId()!=drag.token() ||
                !chest.cursor().equals(drag.before())) return false;
        return !interestedInChestDrag() || nativeAction(chest,ChestView.Phase.ACTION,
                view->api.menus.drag(view,drag,view::active));
    }
    @Override public boolean interestedInChestClose() {
        return online && !closed && listening(InventoryCloseEvent.getHandlerList());
    }
    @Override public void chestClosed(ClosedChest chest) {
        owner();
        if (!interestedInChestClose() || locked(chest.player())) return;
        var player=api.current(chest.player());
        if (player==null) return;
        var previous=nativeChests.get(player);
        if (previous!=null) {
            if (previous.phase==ChestView.Phase.CLOSE) return;
            previous.abort();
        }
        var view=new ChestView(api,player,chest,ChestView.Phase.CLOSE);
        nativeChests.put(player,view);
        try { forward(new InventoryCloseEvent(view)); }
        finally {
            if (previous==null) nativeChests.remove(player);
            else nativeChests.put(player,previous);
            view.retire();
        }
    }
    private final Map<UUID,Boolean> handlingClicks=new HashMap<>();
    private final Map<UUID,Boolean> handlingChanges=new HashMap<>();
    private final Map<UUID,Boolean> handlingMoves=new HashMap<>();
    boolean activePlayer(UUID id,Player player) {
        return !closed && api.current(id)==player && !locked(id);
    }
    private BooleanSupplier beginAction(Map<UUID,Boolean> active,UUID id,Player player) {
        if (player==null || active.putIfAbsent(id,true)!=null) return null;
        return ()->Boolean.TRUE.equals(active.get(id)) && activePlayer(id,player);
    }
    @Override public boolean interestedInChanges(UUID id) {
        return handlingChanges.containsKey(id) || bus.hasChangeRules();
    }
    @Override public boolean denyChange(dev.soil.api.Soil.BlockChange change) {
        owner();
        var id=change.player();
        if (closed || locked(id)) return true;
        var live=beginAction(handlingChanges,id,api.current(id));
        if (live==null) return true;
        try {
            return bus.denied(change,live) || !live.getAsBoolean();
        } finally { handlingChanges.remove(id); }
    }
    @Override public boolean interestedInInteract(UUID id) {
        // A callback can unregister the last hook before re-entering the Forge adapter.
        return handlingClicks.containsKey(id) || bus.hasClickRules() || listening(PlayerInteractEvent.getHandlerList());
    }
    @Override public UseResult interact(Interaction click) {
        owner();
        var original=click.original();
        var id=click.player();
        if (closed || locked(id)) return UseResult.DENIED;
        if (!interestedInInteract(id)) return original;
        var player=api.current(id);
        if (player==null && !handlingClicks.containsKey(id)) return original;
        var live=beginAction(handlingClicks,id,player);
        if (live==null) return UseResult.DENIED;
        try {
            var pos=click.pos();
            var hit=click.hit();
            var stack=click.stack();
            boolean nativeOnly=click.nativeBlock() || !api.knownBlock(click.block()) || stack.nativeOnly()
                    || stack.amount()>0 && api.itemType(stack)==null;
            if (bus.hasClickRules() && bus.denied(new dev.soil.api.Soil.BlockClick(id,pos.world(),
                    (int)pos.x(),(int)pos.y(),(int)pos.z(),click.block(),click.face(),stack.key(),
                    stack.amount(),click.offHand(),hit!=null,nativeOnly),live)) return UseResult.DENIED;
            if (!live.getAsBoolean()) return UseResult.DENIED;
            // No synthetic Material or mutable native object in plugin code.
            if (nativeOnly || !listening(PlayerInteractEvent.getHandlerList())) return original;
            var event=new PlayerInteractEvent(player,hit==null ? Action.LEFT_CLICK_BLOCK : Action.RIGHT_CLICK_BLOCK,
                    api.stack(stack),api.block(pos),org.bukkit.block.BlockFace.valueOf(click.face()),
                    click.offHand() ? org.bukkit.inventory.EquipmentSlot.OFF_HAND : org.bukkit.inventory.EquipmentSlot.HAND,
                    hit==null ? null : new org.bukkit.util.Vector(hit.x(),hit.y(),hit.z()));
            // Bukkit's constructor assumes ALLOW for a block. Leaving that
            // default in place would force use on Forge even when sneaking.
            event.setUseInteractedBlock(org.bukkit.event.Event.Result.valueOf(original.block().name()));
            event.setUseItemInHand(org.bukkit.event.Event.Result.valueOf(original.item().name()));
            if (!forward(event,live) || !live.getAsBoolean()
                    || event.useInteractedBlock()==null || event.useItemInHand()==null) return UseResult.DENIED;
            return original.merge(Use.valueOf(event.useInteractedBlock().name()),Use.valueOf(event.useItemInHand().name()));
        } finally {
            handlingClicks.remove(id);
        }
    }
    @Override public boolean interestedInPlace() { return listening(BlockPlaceEvent.getHandlerList()); }
    @Override public boolean place(Placement change) {
        owner();
        var id=change.player();
        if (closed || locked(id) || handlingChanges.containsKey(id)) return true;
        if (!interestedInPlace()) return false;
        if (change.stack().amount()>0 && api.itemType(change.stack())==null) return false;
        var player=api.current(id);
        var live=beginAction(handlingChanges,id,player);
        if (live==null) return true;
        try {
            var previous=change.replaced().stream().map(api::snapshot).toList();
            var clicked=api.block(change.against());
            var stack=api.stack(change.stack());
            var slot=change.offHand() ? org.bukkit.inventory.EquipmentSlot.OFF_HAND : org.bukkit.inventory.EquipmentSlot.HAND;
            if (stack==null) stack=new ItemStack(Material.AIR);
            var event=previous.size()==1 ?
                    new BlockPlaceEvent(previous.get(0).getBlock(),previous.get(0),clicked,stack,player,true,slot) :
                    new BlockMultiPlaceEvent(previous,clicked,stack,player,true,slot);
            return !forward(event,live) || event.isCancelled() || !event.canBuild() || !live.getAsBoolean();
        } finally { handlingChanges.remove(id); }
    }
    @Override public boolean interestedInBreak() { return listening(BlockBreakEvent.getHandlerList()); }
    @Override public boolean interestedInDrop(UUID id) { return !closed && hands.drops(id); }
    @Override public boolean interestedInSwap(UUID id) { return !closed && hands.swaps(id); }
    @Override public boolean interestedInHeld(UUID id) { return !closed && hands.selections(id); }
    @Override public boolean denyHeld(UUID id,int previous,int next) {
        owner();
        return closed || locked(id) || hands.denyHeld(api,id,previous,next);
    }
    @Override public boolean denyDrop(UUID id,StackData stack) {
        owner();
        return closed || locked(id) || hands.denyDrop(api,id,stack);
    }
    @Override public HandSwap swapHands(UUID id,HandSwap proposal) {
        owner();
        return closed || locked(id) ? null : hands.swap(api,id,proposal);
    }
    @Override public boolean interestedInEntityUse(UUID player,boolean precise) {
        return online && !closed && entityUses.interested(player,precise);
    }
    @Override public boolean entityUse(EntityUse input) {
        owner();
        return online && !closed && entityUses.use(input,-1,null);
    }
    @Override public boolean interestedInStandManipulation(UUID player) {
        return online && !closed && entityUses.interestedInStand(player);
    }
    @Override public boolean manipulateStand(EntityUse input,int slot,StackData held) {
        owner();
        return online && !closed && held!=null && entityUses.use(input,slot,held);
    }
    @Override public boolean interestedInFrameChange(UUID player) {
        return online && !closed && entityUses.interestedInFrame(player);
    }
    @Override public boolean changeFrame(EntityUse input,StackData proposed,boolean place) {
        owner();
        return online && !closed && proposed!=null && entityUses.changeFrame(input,proposed,place);
    }
    @Override public boolean interestedInBucket(UUID id,boolean fill) {
        return online && !closed && (handlingChanges.containsKey(id) || listening(fill ?
                PlayerBucketFillEvent.getHandlerList() : PlayerBucketEmptyEvent.getHandlerList()));
    }
    @Override public boolean bucket(BucketUse input) {
        owner();
        var id=input.player();
        var player=api.current(id);
        if (closed || player==null || locked(id) || handlingChanges.containsKey(id)) return false;
        if (!interestedInBucket(id,input.fill())) return true;
        var type=api.itemType(input.bucket());
        if (type==null || api.itemType(input.result())==null) return true;
        var live=beginAction(handlingChanges,id,player);
        if (live==null) return false;
        try {
            var affected=api.block(input.affected());
            var clicked=input.affected().equals(input.clicked()) ? affected : api.block(input.clicked());
            var face=org.bukkit.block.BlockFace.valueOf(input.face());
            var hand=input.offHand() ? org.bukkit.inventory.EquipmentSlot.OFF_HAND : org.bukkit.inventory.EquipmentSlot.HAND;
            var result=api.stack(input.result());
            PlayerBucketEvent event=input.fill() ?
                    new PlayerBucketFillEvent(player,affected,clicked,face,type,result,hand) :
                    new PlayerBucketEmptyEvent(player,affected,clicked,face,type,result,hand);
            // A replacement ItemStack can run plugin code even from its getters.
            if (!forward(event,live) || event.isCancelled() || !live.getAsBoolean()) return false;
            var offered=event.getItemStack();
            return input.result().equals(api.encode(offered)) && !event.isCancelled() &&
                    event.getItemStack()==offered && live.getAsBoolean();
        } finally { handlingChanges.remove(id); }
    }
    private final Set<Position> transferring=new HashSet<>();
    @Override public boolean interestedInHopperMove() {
        return online && !closed && listening(InventoryMoveItemEvent.getHandlerList());
    }
    @Override public boolean interestedInHopperPickup() {
        return online && !closed && pickups.hopperInterested();
    }
    @Override public boolean hopperMove(HopperMove input) {
        owner();
        if (closed) return false;
        var source=input.source().location();
        var target=input.destination().location();
        if (source.equals(target) || transferring.contains(source) || transferring.contains(target)) return false;
        if (!listening(InventoryMoveItemEvent.getHandlerList()) || api.itemType(input.item())==null) return true;
        transferring.add(source);
        transferring.add(target);
        try (var from=new StorageInventory(api,input.source());var to=new StorageInventory(api,input.destination())) {
            var event=new InventoryMoveItemEvent(from.inventory,api.stack(input.item()),to.inventory,input.push());
            // The bridge has not debited the source. An edited result must never mint a replacement stack.
            return forward(event) && !closed && !event.isCancelled() && input.item().equals(api.encode(event.getItem()));
        } finally {
            transferring.remove(source);
            transferring.remove(target);
        }
    }
    @Override public boolean hopperPickup(HopperPickup input) {
        owner();
        var at=input.inventory().location();
        if (closed || !transferring.add(at)) return false;
        try { return pickups.collect(api,input) && !closed; }
        finally { transferring.remove(at); }
    }
    @Override public boolean interestedInPickup() { return !closed && pickups.interested(); }
    @Override public PickupResult pickup(Pickup input,BooleanSupplier current) {
        owner();
        if (closed || locked(input.player())) return new PickupResult(true,input.delay());
        return pickups.fire(api,input,current);
    }
    @Override public BreakResult breaking(UUID id,Position pos,int experience) {
        owner();
        var denied=new BreakResult(true,experience,true);
        if (closed || locked(id) || handlingChanges.containsKey(id)) return denied;
        if (!interestedInBreak()) return new BreakResult(false,experience,true);
        var player=api.current(id);
        var live=beginAction(handlingChanges,id,player);
        if (live==null) return denied;
        try {
            var event=new BlockBreakEvent(api.block(pos),player);
            event.setExpToDrop(experience);
            if (!forward(event,live) || event.isCancelled() || !live.getAsBoolean())
                return denied;
            return new BreakResult(false,Math.max(0,event.getExpToDrop()),event.isDropItems());
        } finally { handlingChanges.remove(id); }
    }
    @Override public Chat chat(UUID id,String raw,String decorated) {
        if (closed) return new Chat(true,null);
        // Unauthenticated text must not enter formatters, chat bridges or other listeners.
        if (locked(id)) {
            var player=api.current(id);
            if (player!=null) player.sendMessage("You must be authenticated to chat.");
            return new Chat(true,null);
        }
        var result=chat.process(id,raw,decorated);
        return locked(id) ? new Chat(true,null) : result;
    }
    @Override public Chat commandLine(UUID id,String line) {
        owner();
        boolean restricted=locked(id);
        if (!listening(PlayerCommandPreprocessEvent.getHandlerList())) return new Chat(restricted,line);
        var player=api.player(id);
        if (player==null) return new Chat(true,line);
        var event=new PlayerCommandPreprocessEvent(player,"/"+line);
        callEvent(event);
        var text=event.getMessage();
        if (event.isCancelled() || text==null || !text.startsWith("/") || text.length()<2) return new Chat(true,line);
        if (restricted || locked(id)) {
            // Never forward a locked session's input to a colliding Forge literal.
            // Only the original, unmodified line can reach the actual AuthMe owner.
            if (auth!=null && text.equals("/"+line) && auth.command(line)) commands.dispatch(player,line);
            return new Chat(true,line);
        }
        return new Chat(false,text.substring(1));
    }
    @Override public void close() {
        if (closed) return;
        if (host!=null) owner();
        closed=true;
        hands.stop();
        pickups.stop();
        if (entityUses!=null) entityUses.stop();
        if (api!=null) api.stopping();
        try {
            if (online) {
                for (var world:api.worlds()) callEvent(new WorldUnloadEvent(world));
            }
            if (initialized) disablePlugins();
        } finally {
            bus.close();
            scheduler.close();
            if (api!=null) { api.clear();CmiAccess.detach(api); }
            for (int i=entries.size()-1;i>=0;--i) {
                var e=entries.get(i);
                try { e.loader.close(); }
                catch(Exception t) { PluginAccess.error("Closing "+e.info.name(),t); }
            }
            declaredBy.clear();
            entries.clear();
            byName.clear();
            online=false;
        }
    }
}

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
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.StandardMessenger;
import net.kyori.adventure.text.Component;

/** Single instance per dedicated server. Public only at the class loader boundary. */
public final class PluginRuntime extends Events implements Bridge {
    private static final class Entry {
        final ExtensionLoader loader;
        final Descriptor info;
        final List<Permission> permissions=new ArrayList<>();
        JavaPlugin plugin;
        boolean loaded,failed,disabling;
        Entry(ExtensionLoader loader) { this.loader=loader;this.info=loader.description; }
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
    private final Set<String> queries=new HashSet<>();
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
        owner();
        Player player=api.current(id);
        if (player==null || locked(id)) return from;
        if (!movementListener()) return null;
        var original=api.location(to);
        var event=new PlayerMoveEvent(player,api.location(from),original.clone());
        callEvent(event);
        if (event.isCancelled() || event.getTo()==null || locked(id)) return from;
        return original.equals(event.getTo()) ? null : api.position(event.getTo());
    }
    private volatile boolean closed;
    private final ChatEvents chat=new ChatEvents(this);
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
        try {
            dependencies(e,true);
            PluginAccess.call(p,()->{
                for (var permission:p.getDescription().getPermissions()) {
                    addPermission(permission);
                    e.permissions.add(permission);
                }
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
        if (e.plugin!=null && p.isEnabled()) {
            callEvent(new PluginDisableEvent(p));
            try { PluginAccess.call(p,()->{p.setEnabled(false);return null;}); }
            catch(Throwable t) { PluginAccess.error(p.getName()+" disable",t); }
        }
        cleanup(e,"executor services",e.loader.executors::stop);
        if (p==null) return;
        cleanup(e,"channels",()->bus.disable(p));
        cleanup(e,"listeners",()->HandlerList.unregisterAll(p));
        cleanup(e,"commands",()->commands.remove(p));
        cleanup(e,"help",()->api.help.remove(p));
        cleanup(e,"services",()->services.unregisterAll(p));
        cleanup(e,"channels",()->{
            messenger.unregisterIncomingPluginChannel(p);
            messenger.unregisterOutgoingPluginChannel(p);
        });
        cleanup(e,"attachments",()->api.detach(p));
        for (var permission:e.permissions) cleanup(e,permission.getName(),()->removePermission(permission));
        e.permissions.clear();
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
    @Override public boolean tryQuiesce() { owner();return online && !closed && bus.tryQuiesce(); }
    @Override public void resumeChannels() { owner();if (!closed) bus.resumeChannels(); }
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
            syncCommands();
        }
    }
    private void syncCommands() { if (dirty) { dirty=false; host.commands(labels()); } }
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
    List<String> diagnostics(String[] args) {
        owner();
        if (args.length==0) return status();
        if (args.length==1 && args[0].equalsIgnoreCase("channels")) return bus.status();
        if (args.length==1 && args[0].equalsIgnoreCase("chunks")) return List.of(host.chunkStatus());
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
        return List.of("Usage: /soilplugins [channels | chunks | nodes [prefix | *] [page] | permission <online player> <node>]");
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
            if (!entry.disabling && !entry.failed && entry.plugin.isEnabled()) return api.pluginPermission(id,key);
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
        api.entering(id);
        try { callEvent(event); } finally { api.admitted(id); }
        if (event.getResult()==PlayerLoginEvent.Result.ALLOWED) return null;
        api.retire(id);
        return Messages.json(event.kickMessage());
    }
    @Override public void joined(UUID id) {
        owner();
        Player player=api.player(id);
        if (player==null) return;
        if (auth!=null) auth.entered(player);
        var event=new PlayerJoinEvent(player,(Component)null);
        callEvent(event);
        if (event.joinMessage()!=null) api.broadcast(event.joinMessage(),null);
    }
    @Override public void quit(UUID id) {
        owner();
        Player player=api.current(id);
        if (player==null) return;
        try {
            var event=new PlayerQuitEvent(player,(Component)null);
            callEvent(event);
            if (event.quitMessage()!=null) api.broadcast(event.quitMessage(),id);
        } finally {
            if (auth!=null) auth.left(player);
            api.retire(id);
        }
    }
    @Override public void changedWorld(UUID id,String from) {
        owner();
        Player player=api.player(id);
        World old=api.world(from);
        if (player!=null && old!=null) callEvent(new PlayerChangedWorldEvent(player,old));
    }
    @Override public void respawn(UUID id) {
        owner();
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
    private final Map<Player,ChestView> closingChests=new IdentityHashMap<>();
    ChestView closingChest(Player player) { owner();return closingChests.get(player); }
    @Override public boolean interestedInChestClose() {
        return online && !closed && listening(InventoryCloseEvent.getHandlerList());
    }
    @Override public void chestClosed(ClosedChest chest) {
        owner();
        if (!interestedInChestClose() || locked(chest.player())) return;
        var player=api.current(chest.player());
        if (player==null || closingChests.containsKey(player)) return;
        var view=new ChestView(api,player,chest);
        closingChests.put(player,view);
        try { callEvent(new InventoryCloseEvent(view)); }
        finally { closingChests.remove(player);view.retire(); }
    }
    private final Set<UUID> handlingClicks=new HashSet<>();
    @Override public boolean interestedInInteract() {
        // A callback can unregister the last hook before re-entering the Forge adapter.
        return !handlingClicks.isEmpty() || bus.hasClickRules() || listening(PlayerInteractEvent.getHandlerList());
    }
    @Override public UseResult interact(Interaction click) {
        owner();
        var original=click.original();
        var id=click.player();
        if (closed || locked(id)) return UseResult.DENIED;
        if (!interestedInInteract()) return original;
        var player=api.current(id);
        if (player==null) return original;
        if (!handlingClicks.add(id)) return UseResult.DENIED;
        try {
            var pos=click.pos();
            var hit=click.hit();
            var stack=click.stack();
            boolean nativeOnly=click.nativeBlock() || !api.knownBlock(click.block()) || stack.nativeOnly()
                    || stack.amount()>0 && api.itemType(stack)==null;
            if (bus.hasClickRules() && bus.denied(new dev.soil.api.Soil.BlockClick(id,pos.world(),
                    (int)pos.x(),(int)pos.y(),(int)pos.z(),click.block(),click.face(),stack.key(),
                    stack.amount(),click.offHand(),hit!=null,nativeOnly))) return UseResult.DENIED;
            if (closed || api.current(id)!=player || locked(id)) return UseResult.DENIED;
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
            callEvent(event);
            if (closed || api.current(id)!=player || locked(id)
                    || event.useInteractedBlock()==null || event.useItemInHand()==null) return UseResult.DENIED;
            return original.merge(Use.valueOf(event.useInteractedBlock().name()),Use.valueOf(event.useItemInHand().name()));
        } finally {
            handlingClicks.remove(id);
        }
    }
    @Override public boolean interestedInPlace() { return listening(BlockPlaceEvent.getHandlerList()); }
    @Override public boolean place(Placement change) {
        owner();
        if (!interestedInPlace()) return false;
        if (change.stack().amount()>0 && api.itemType(change.stack())==null) return false;
        Player player=api.player(change.player());
        if (player==null) return false;
        var previous=change.replaced().stream().map(api::snapshot).toList();
        var clicked=api.block(change.against());
        var stack=api.stack(change.stack());
        var slot=change.offHand() ? org.bukkit.inventory.EquipmentSlot.OFF_HAND : org.bukkit.inventory.EquipmentSlot.HAND;
        if (stack==null) stack=new ItemStack(Material.AIR);
        var event=previous.size()==1 ?
                new BlockPlaceEvent(previous.get(0).getBlock(),previous.get(0),clicked,stack,player,true,slot) :
                new BlockMultiPlaceEvent(previous,clicked,stack,player,true,slot);
        callEvent(event);
        return event.isCancelled() || !event.canBuild();
    }
    @Override public BreakResult breaking(UUID id,Position pos,int experience) {
        owner();
        if (!listening(BlockBreakEvent.getHandlerList())) return new BreakResult(false,experience);
        var player=api.player(id);
        if (player==null) return new BreakResult(false,experience);
        var event=new BlockBreakEvent(api.block(pos),player);
        event.setExpToDrop(experience);
        callEvent(event);
        return new BreakResult(event.isCancelled(),Math.max(0,event.getExpToDrop()));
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

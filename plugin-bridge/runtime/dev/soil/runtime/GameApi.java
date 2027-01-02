package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import dev.soil.api.Soil.Decision;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import net.kyori.adventure.text.*;
import net.kyori.adventure.text.flattener.ComponentFlattener;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.configuration.serialization.ConfigurationSerialization;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;

/** The server interface is intentionally strict. Unknown operations report their full signature. */
final class GameApi {
    final PluginRuntime runtime;
    final Metadata metadata;
    TeamViews teams;
    final Host host;
    final Server server;
    final ServerInfo info;
    private final Map<UUID,SenderView> sessions=new ConcurrentHashMap<>();
    // Forge adds a player to PlayerList before PlayerLoggedInEvent. During Bukkit's
    // PlayerLoginEvent the candidate must not appear as an existing online session.
    private final Set<UUID> pendingLogins=ConcurrentHashMap.newKeySet();
    private final Set<UUID> retiring=new HashSet<>();
    boolean entering(UUID id) {
        owner();
        var view=sessions.get(id);
        if (view==null || view.awaitingJoin || !pendingLogins.add(id)) return false;
        view.awaitingJoin=true;
        return true;
    }
    void loginEventDone(UUID id) { owner();pendingLogins.remove(id); }
    Player joining(UUID id) {
        if (pendingLogins.contains(id)) return null;
        var player=player(id);
        if (player!=null) sessions.get(id).awaitingJoin=false;
        return player;
    }
    boolean abortLogin(UUID id) {
        // Forge can post logout after login checks but before the join callback.
        var view=sessions.get(id);
        if (view==null || !view.awaitingJoin) return false;
        retire(id);
        return true;
    }
    private final OfflineDirectory profiles;
    private final Map<String,WorldView> dimensions=new LinkedHashMap<>();
    private volatile Map<String,World> worldIndex=Map.of();
    private volatile List<World> worldSnapshot=List.of();
    private final ArrayBlockingQueue<Runnable> outgoing=new ArrayBlockingQueue<>(4096);
    private final Set<CompletableFuture<?>> loading=new HashSet<>();
    private final TickRates rates=new TickRates();
    private final Registries registries;
    final PluginHelp help=new PluginHelp();
    final Menus menus=new Menus(this);
    final ItemAdapter items;
    final BlockAdapter blocks;
    final TagIndex tags;
    private SenderView console;
    private org.bukkit.plugin.SimplePluginManager manager;
    private UnsafeValues unsafe;
    private volatile boolean stopping;
    // Compatibility views, never imported from a different server's YAML.
    private final Server.Spigot spigot=new Server.Spigot() {
        private final YamlConfiguration config=new YamlConfiguration();
        private final YamlConfiguration bukkit=new YamlConfiguration();
        private final YamlConfiguration paper=new YamlConfiguration();
        {
            config.set("settings.bungeecord",false);
            paper.set("proxies.velocity.enabled",false);
            paper.set("settings.velocity-support.enabled",false);
        }
        @Override public YamlConfiguration getConfig() { return config; }
        @Override public YamlConfiguration getSpigotConfig() { return config; }
        @Override public YamlConfiguration getBukkitConfig() { return bukkit; }
        @Override public YamlConfiguration getPaperConfig() { return paper; }
        @Override public void broadcast(BaseComponent message) { GameApi.this.broadcast(Messages.component(message),null); }
        @Override public void broadcast(BaseComponent... message) { GameApi.this.broadcast(Messages.component(message),null); }
    };
    GameApi(PluginRuntime runtime) {
        this.runtime=runtime;
        this.metadata=new Metadata(runtime);
        this.host=runtime.host;
        this.info=host.info();
        this.profiles=new OfflineDirectory(this);
        this.registries=new Registries(host);
        this.items=new ItemAdapter(host);
        this.blocks=new BlockAdapter(this);
        this.tags=new TagIndex(host,registries);
        server=new dev.soil.runtime.v1_20_R1.ServerAdapter(this::serverCall);
    }
    void initialize() {
        // A Forge registration may use a vanilla implementation and namespace
        // without having any corresponding material in the installed API.
        var itemKeys=new HashSet<String>();
        var blockKeys=new HashSet<String>();
        for (Material type:Material.values()) {
            if (type.isLegacy() || !type.getKey().getNamespace().equals("minecraft")) continue;
            if (type.isItem() && !type.isAir()) itemKeys.add(type.getKey().getKey());
            if (type.isBlock()) blockKeys.add(type.getKey().getKey());
        }
        host.materialKeys(Set.copyOf(itemKeys),Set.copyOf(blockKeys));
        // Paper Criteria constants ask the initialized Bukkit server for their definition.
        teams=new TeamViews(this);
        Effects.initialize(host.effectTypes());
        if (ConfigurationSerialization.getClassByAlias("ItemMeta")==null)
            ConfigurationSerialization.registerClass(SerializedItemMeta.class,"ItemMeta");
        runtime.commands=new PluginCommands(runtime,server);
        manager=new org.bukkit.plugin.SimplePluginManager(server,runtime.commands);
        manager.paperPluginManager=runtime;
        runtime.attachPermissions(manager);
        runtime.addPermission(new Permission("soil.plugins",PermissionDefault.OP));
        runtime.addPermission(new Permission("bukkit.broadcast.user",PermissionDefault.TRUE));
        runtime.addPermission(new Permission("bukkit.broadcast.admin",PermissionDefault.OP));
        console=new SenderView(this,null,host::console);
    }
    void owner() { runtime.owner(); }
    void stopping() {
        stopping=true;
        List<CompletableFuture<?>> pending;
        synchronized(loading) {
            pending=List.copyOf(loading);
            loading.clear();
        }
        // Plugin cancellation handlers may call back into this API.
        for (var future:pending) future.cancel(false);
    }
    CompletableFuture<Chunk> requestChunk(String world,int x,int z,boolean generate,Supplier<Chunk> result) {
        if (x < -1875000 || x >= 1875000 || z < -1875000 || z >= 1875000)
            return CompletableFuture.failedFuture(new IllegalArgumentException("Chunk outside the world"));
        return requestLoad(answer->host.requestChunk(world,x,z,generate).thenApply(loaded->{
            owner();
            if (answer.isDone()) return null;
            if (loaded) return result.get();
            if (!generate) return null;
            throw new IllegalStateException("Failed to load chunk");
        }));
    }

    /** Reserve before crossing threads and hold capacity until all native work settles.
     * Cancelling an observer does not remove tickets shared with other requests. */
    <T> CompletableFuture<T> requestLoad(Function<CompletableFuture<T>,CompletableFuture<T>> start) {
        var answer=new CompletableFuture<T>();
        var context=Thread.currentThread().getContextClassLoader();
        synchronized(loading) {
            if (stopping || loading.size()>=128)
                return CompletableFuture.failedFuture(new RejectedExecutionException("Chunk request unavailable"));
            loading.add(answer);
        }
        Runnable release=()->{ synchronized(loading) { loading.remove(answer); } };
        try {
            send(()->{
                if (answer.isDone()) { release.run();return; }
                try {
                    owner();
                    start.apply(answer).whenComplete((value,failure)->{
                        release.run();
                        if (answer.isDone()) return;
                        try {
                            owner();
                            PluginAccess.call(context,()->{
                                if (failure==null) answer.complete(value);
                                else {
                                    PluginAccess.fatal(failure);
                                    answer.completeExceptionally(PluginAccess.root(failure));
                                }
                                return null;
                            });
                        } catch (Throwable t) { PluginAccess.fatal(t);answer.completeExceptionally(t); }
                    });
                } catch (Throwable t) { release.run();PluginAccess.fatal(t);answer.completeExceptionally(t); }
            });
        } catch (RuntimeException e) { release.run();answer.completeExceptionally(e); }
        return answer;
    }
    void clear() {
        stopping();
        if (ConfigurationSerialization.getClassByAlias("ItemMeta")==SerializedItemMeta.class)
            ConfigurationSerialization.unregisterClass("ItemMeta");
        for (UUID id:List.copyOf(sessions.keySet())) retire(id);
        if (console!=null) console.clear();
        worldIndex=Map.of();
        worldSnapshot=List.of();
        dimensions.clear();
        metadata.clear();
        outgoing.clear();
    }
    void detach(Plugin p) {
        metadata.detach(p);
        if (console!=null) console.detach(p);
        sessions.values().forEach(view->view.detach(p));
    }
    void flush() {
        rates.tick();
        // Publish immutable player metadata from the owner. Ordinary game operations
        // still fetch live data and can never run from a plugin worker.
        if (host.tick()%10==0) {
            for (var entry:sessions.entrySet()) {
                var data=host.user(entry.getKey());
                if (data!=null) entry.getValue().update(data);
            }
        }
        for(int limit=512;limit>0;--limit) {
            Runnable action=outgoing.poll();
            if (action==null) break;
            try { action.run(); }
            catch (Throwable t) { PluginAccess.error("Plugin message",t); }
        }
    }
    void send(Runnable action) {
        if (stopping) return;
        if (host.primary()) action.run();
        else if (!outgoing.offer(action)) throw new RejectedExecutionException("Outgoing plugin message queue full");
    }
    CommandSender console() { return console.handle; }
    CommandSender sender(Sender from) {
        if (from.player()!=null) return player(from.player());
        if (!from.admin()) return null;
        return new SenderView(this,null,from.output()).handle;
    }
    Player current(UUID id) {
        if (pendingLogins.contains(id)) return null;
        var view=sessions.get(id);
        return view==null ? null : (Player)view.handle;
    }
    Player player(UUID id) {
        if (!host.primary()) return current(id);
        if (retiring.contains(id)) return null;
        User user=host.user(id);
        if (user==null) return null;
        var view=sessions.get(id);
        if (view==null) {
            // A later login listener must not recreate a synchronously disconnected candidate.
            if (pendingLogins.contains(id)) return null;
            profiles.seen(user);
            view=new SenderView(this,user,null);
            sessions.put(id,view);
        } else view.update(user);
        return (Player)view.handle;
    }
    boolean pluginPermission(UUID id,String name) {
        if (player(id)==null) return false;
        return sessions.get(id).pluginPermission(name);
    }
    Decision attachment(UUID id,String name) {
        var view=sessions.get(id);
        return view==null ? Decision.UNSET : view.attachment(name);
    }
    void loginSnapshot(Player player,boolean enable) {
        var session=sessions.get(player.getUniqueId());
        if (session!=null && session.handle==player) {
            if (enable) menus.retire(player.getUniqueId());
            session.loginSnapshot(enable);
        }
    }
    void retireAfterQuit(Player player) {
        var id=player.getUniqueId();
        var view=sessions.get(id);
        if (view==null || view.handle!=player) return;
        try {
            if (!stopping) view.snapshotQuit();
        } finally {
            if (sessions.get(id)==view) retire(id);
        }
    }
    void retire(UUID id) {
        try { menus.retire(id); }
        finally {
            var view=sessions.remove(id);
            if (view!=null) {
                // Forge still lists this connection while retirement callbacks run.
                retiring.add(id);
                try { menus.left((Player)view.handle);profiles.left(id);view.clear(); }
                finally { retiring.remove(id); }
            }
        }
    }
    List<Player> players() {
        var ids=host.primary() ? host.online().stream() : sessions.keySet().stream();
        return ids.filter(id->!pendingLogins.contains(id)).map(this::player).filter(Objects::nonNull).toList();
    }
    private Player find(Object value,boolean partial) {
        if (value instanceof UUID id) return pendingLogins.contains(id) ? null : player(id);
        String name=Descriptor.key((String)value);
        Player best=null;
        for (Player p:players()) {
            var test=Descriptor.key(p.getName());
            if (name.equals(test)) return p;
            if (partial && test.startsWith(name) && (best==null || test.length()<best.getName().length())) best=p;
        }
        return best;
    }
    List<World> worlds() {
        if (!host.primary()) return worldSnapshot;
        var result=new ArrayList<World>();
        for (Level level:host.levels()) {
            var view=dimensions.computeIfAbsent(level.key(),k->new WorldView(this,level));
            result.add(view.handle);
        }
        var index=new HashMap<String,World>();
        for (World w:result) {
            index.put(w.getKey().toString(),w);
            index.put(w.getUID().toString(),w);
            index.put(Descriptor.key(w.getName()),w);
        }
        worldIndex=Map.copyOf(index);
        worldSnapshot=List.copyOf(result);
        return result;
    }
    World world(Object id) {
        String key=Descriptor.key(id.toString());
        World world=worldIndex.get(key);
        if (world==null && host.primary()) {
            worlds();
            world=worldIndex.get(key);
        }
        return world;
    }
    org.bukkit.entity.Entity entity(EntityInfo view) {
        if (view==null) return null;
        if (view.key().equals("minecraft:player")) return current(view.id());
        boolean pearl=view.key().equals("minecraft:ender_pearl");
        Class<? extends org.bukkit.entity.Entity> type=pearl ? org.bukkit.entity.EnderPearl.class : org.bukkit.entity.Entity.class;
        return PluginAccess.proxy(type,"SoilEntity{"+view.key()+" "+view.id()+"}",(target,m,a)->{
            owner();
            return switch (m.getName()) {
                case "getShooter" -> view.shooter()==null ? null : current(view.shooter());
                case "eject" -> host.eject(view.id());
                default -> entityValue(view,target,m,a);
            };
        });
    }
    Object entityValue(EntityInfo view,Object target,Method m,Object[] a) throws Throwable {
        return switch (m.getName()) {
            case "getUniqueId" -> view.id();
            case "getEntityId" -> view.numericId();
            case "getWorld" -> world(view.position().world());
            case "getLocation" -> {
                Location loc=location(view.position());
                if (a.length==0) yield loc;
                if (a[0]==null) yield null;
                var dest=(Location)a[0];
                dest.setWorld(loc.getWorld());dest.setX(loc.getX());dest.setY(loc.getY());dest.setZ(loc.getZ());
                dest.setYaw(loc.getYaw());dest.setPitch(loc.getPitch());
                yield dest;
            }
            case "getVelocity" -> new org.bukkit.util.Vector(view.dx(),view.dy(),view.dz());
            case "getType" -> Arrays.stream(org.bukkit.entity.EntityType.values())
                    .filter(t->t!=org.bukkit.entity.EntityType.UNKNOWN && t.getKey().toString().equals(view.key()))
                    .findFirst().orElse(org.bukkit.entity.EntityType.UNKNOWN);
            default -> PluginAccess.fallback(target,m,a);
        };
    }
    Location location(Position p) {
        return new Location(Objects.requireNonNull(world(p.world()),p.world()),p.x(),p.y(),p.z(),p.yaw(),p.pitch());
    }
    Position position(Location pos) {
        owner();
        pos.checkFinite();
        var world=Objects.requireNonNull(pos.getWorld());
        if (world(world.getUID())!=world) throw new IllegalArgumentException("Foreign world");
        return new Position(world.getKey().toString(),pos.getX(),pos.getY(),pos.getZ(),pos.getYaw(),pos.getPitch());
    }
    Block block(Position pos) { return location(pos).getBlock(); }
    BlockState snapshot(Replaced previous) {
        var pos=previous.position();
        var block=block(pos);
        return dimensions.get(pos.world()).state(block,previous.state());
    }
    StackData encode(org.bukkit.inventory.ItemStack item) {
        if (item==null || item.getAmount()<=0 || item.getType().isAir()) return StackData.EMPTY;
        if (!item.getType().isItem()) throw new IllegalArgumentException("No item for "+item.getType());
        return new StackData(item.getType().getKey().toString(),item.getAmount(),items.tag(item));
    }
    org.bukkit.inventory.ItemStack stack(StackData data) {
        if (data.amount()<=0) return null;
        var type=itemType(data);
        if (type==null) throw new UnsupportedOperationException("No lossless Bukkit item for "+data.key());
        var result=new org.bukkit.inventory.ItemStack(type,data.amount());
        if (!data.tag().isEmpty()) result.setItemMeta(items.meta(type,data.tag()));
        return result;
    }
    private static Material exactMaterial(String name) {
        if (!name.startsWith("minecraft:")) return null;
        // matchMaterial accepts punctuation and spelling aliases. Registry keys must match exactly.
        var type=Material.matchMaterial(name);
        return type!=null && !type.isLegacy() && type.getKey().toString().equals(name) ? type : null;
    }
    boolean knownBlock(String key) {
        var type=exactMaterial(key);
        return type!=null && type.isBlock();
    }
    Material itemType(StackData data) {
        if (data.nativeOnly()) return null;
        var type=exactMaterial(data.key());
        return type!=null && type.isItem() && !type.isAir() ? type : null;
    }
    Material material(String name) {
        var type=exactMaterial(name);
        if (type==null) throw new UnsupportedOperationException("No Bukkit material for "+name);
        return type;
    }
    int broadcast(Component line,UUID except) { return broadcast(line,except,null); }
    private int broadcast(Component line,UUID except,String permission) {
        int sent=0;
        for (var p:players()) {
            if (p.getUniqueId().equals(except) || (permission!=null && !p.hasPermission(permission))) continue;
            p.sendMessage(line);
            sent++;
        }
        if (except==null && (permission==null || console.handle.hasPermission(permission))) console.handle.sendMessage(line);
        return sent;
    }
    boolean dispatch(CommandSender sender,String line) {
        owner();
        if (line.startsWith("/")) line=line.substring(1);
        String label=line.split(" ",2)[0];
        if (!runtime.mayExecute(sender,label)) return false;
        if (runtime.commands.getCommand(label)!=null || label.equalsIgnoreCase("soilplugins"))
            return runtime.commands.dispatch(sender,line);
        if (sender instanceof Player p) {
            if (current(p.getUniqueId())!=p) return false;
            return host.dispatch(p.getUniqueId(),line);
        }
        if (sender instanceof ConsoleCommandSender && sender.isOp()) return host.dispatch(null,line);
        return false;
    }
    private Object serverCall(Object target,Method m,Object[] a) throws Throwable {
        String name=m.getName();
        return switch(name) {
            case "getName" -> "Soil";
            case "getVersion" -> "Soil-"+RuntimeInfo.VERSION+" (MC: 1.20.1)";
            case "getMinecraftVersion" -> "1.20.1";
            case "getBukkitVersion" -> RuntimeInfo.API;
            case "getPluginsFolder" -> host.root().resolve("plugins").toFile();
            case "getWorldContainer" -> host.root().toFile();
            case "getLogger" -> PluginAccess.LOG;
            case "getMaxPlayers" -> info.capacity();
            case "getIp" -> info.address();
            case "getPort" -> info.port();
            case "getViewDistance" -> info.view();
            case "getSimulationDistance" -> info.simulation();
            case "getMotd" -> info.motd();
            case "motd" -> a.length==0 ? Messages.legacy(info.motd()) : PluginAccess.fallback(target,m,a);
            case "getOnlineMode" -> info.online();
            case "isHardcore" -> info.hardcore();
            case "getDefaultGameMode" -> GameMode.valueOf(info.gameMode().toUpperCase(Locale.ROOT));
            case "spigot" -> spigot;
            case "getPluginManager" -> manager==null ? runtime : manager;
            case "getServicesManager" -> runtime.services;
            case "getScoreboardCriteria" -> TeamViews.criteria(this,(String)a[0]);
            case "getScoreboardManager" -> teams.manager;
            case "getScheduler" -> runtime.scheduler;
            case "getGlobalRegionScheduler" -> runtime.scheduler.global;
            case "getAsyncScheduler" -> runtime.scheduler.async;
            case "getRegionScheduler" -> runtime.scheduler.regions;
            case "getMessenger" -> runtime.messenger;
            case "getConsoleSender" -> console.handle;
            case "getCommandMap" -> runtime.commands;
            case "getHelpMap" -> help;
            case "getItemFactory" -> items.factory;
            case "createBlockData" -> blocks.create(a);
            case "createInventory" -> menus.create(a);
            case "getTag" -> tags.get((String)a[0],(NamespacedKey)a[1],(Class<?>)a[2]);
            case "getTags" -> tags.values((String)a[0],(Class<?>)a[1]);
            case "getPluginCommand" -> runtime.commands.getCommand((String)a[0]) instanceof PluginCommand c ? c : null;
            case "dispatchCommand" -> dispatch((CommandSender)a[0],(String)a[1]);
            case "isPrimaryThread","isOwnedByCurrentRegion","isGlobalTickThread" -> host.primary();
            case "isStopping" -> stopping;
            case "getCurrentTick" -> host.tick();
            case "getTickTimes" -> host.tickTimes().clone();
            case "getAverageTickTime" -> Arrays.stream(host.tickTimes()).filter(v->v>0).average().orElse(0)/1_000_000d;
            case "getTPS" -> rates.values();
            case "getWorlds" -> worlds();
            case "getWorld" -> world(a[0]);
            case "getOnlinePlayers","audiences" -> players();
            case "createProfile","createProfileExact","createPlayerProfile" -> {
                UUID uuid=null;
                String userName=null;
                for (Object key:a) {
                    if (key instanceof UUID v) uuid=v;
                    if (key instanceof String v) userName=v;
                }
                yield Profiles.create(uuid,userName);
            }
            case "getPlayer" -> find(a[0],true);
            case "getPlayerExact","getEntity" -> find(a[0],false);
            case "getPlayerUniqueId" -> {
                var p=find(a[0],false);
                yield p==null ? profiles.uuid((String)a[0]) : p.getUniqueId();
            }
            case "getOfflinePlayer","getOfflinePlayerIfCached" -> {
                var p=find(a[0],false);
                yield p!=null ? p : profiles.lookup(a[0],name.endsWith("IfCached"));
            }
            case "getOfflinePlayers" -> profiles.all();
            case "matchPlayer" -> {
                String prefix=Descriptor.key((String)a[0]);
                var p=find(a[0],false);
                yield p!=null ? List.of(p) : players().stream().filter(u->Descriptor.key(u.getName()).contains(prefix)).toList();
            }
            case "broadcast","broadcastMessage" -> broadcast(Messages.component(a[0]),null,a.length>1 ? (String)a[1] : null);
            case "getPermissionMessage" -> "You do not have permission to use this command.";
            case "permissionMessage" -> Component.text(server.getPermissionMessage());
            case "getRegistry" -> registries.get((Class<?>)a[0]);
            case "getUnsafe" -> {
                if (unsafe==null) unsafe=PluginAccess.proxy(UnsafeValues.class,"SoilUnsafeValues",this::unsafeCall);
                yield unsafe;
            }
            default -> PluginAccess.fallback(target,m,a);
        };
    }
    private Object unsafeCall(Object target,Method m,Object[] a) throws Throwable {
        return switch(m.getName()) {
            case "getDataVersion" -> 3465;
            case "getMaterial" -> {
                SerializedItemMeta.checkVersion((int)a[1]);
                var type=Material.getMaterial((String)a[0]);
                yield type==null || type.isLegacy() ? null : type;
            }
            case "getProtocolVersion" -> 763;
            case "isSupportedApiVersion" -> a[0] instanceof String s && s.matches("1\\.(?:1[3-9]|20)");
            case "componentFlattener" -> ComponentFlattener.basic();
            case "plainTextSerializer" -> PlainTextComponentSerializer.plainText();
            case "gsonComponentSerializer" -> GsonComponentSerializer.gson();
            case "colorDownsamplingGsonComponentSerializer" -> GsonComponentSerializer.colorDownsamplingGson();
            case "legacyComponentSerializer" -> LegacyComponentSerializer.legacySection();
            default -> PluginAccess.fallback(target,m,a);
        };
    }
    /** Wall-clock measurements over the most recent 1, 5 and 15 minute windows. */
    private static final class TickRates {
        private final long[] samples=new long[18_002];
        private int count,head;
        synchronized void tick() {
            samples[head]=System.nanoTime();
            head=(head+1)%samples.length;
            count=Math.min(samples.length,count+1);
        }
        synchronized double[] values() {
            double[] rates={20,20,20};
            if (count<2) return rates;
            long end=samples[(head+samples.length-1)%samples.length];
            int i=1;
            for(int index=0;index<3;index++) {
                long window=TimeUnit.MINUTES.toNanos(index==0 ? 1 : index==1 ? 5 : 15);
                while (i<count-1 && end-samples[(head+samples.length-1-i)%samples.length]<window) i++;
                long nanos=end-samples[(head+samples.length-1-i)%samples.length];
                rates[index]=Math.min(20,i*1e9/Math.max(1,nanos));
            }
            return rates;
        }
    }
}

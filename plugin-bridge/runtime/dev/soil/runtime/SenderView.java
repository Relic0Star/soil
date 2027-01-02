package dev.soil.runtime;

import dev.soil.api.Soil.Decision;
import dev.soil.contract.Bridge.User;
import dev.soil.contract.Bridge.Position;
import java.util.concurrent.CompletableFuture;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import dev.soil.contract.Bridge.Abilities;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.function.Consumer;
import net.kyori.adventure.text.*;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.permissions.*;
import org.bukkit.plugin.Plugin;

/** A single login has one Player identity. A later login cannot inherit its tasks or attachments. */
final class SenderView {
    final CommandSender handle;
    private final GameApi api;
    private final Consumer<String> console;
    private final UUID id;
    private final boolean playedBefore;
    private final String name;
    private final PermissibleBase base;
    private final Map<PermissionAttachment,PermissibleBase> attachments=new IdentityHashMap<>();
    private record Grants(PermissibleBase owner,Map<String,Decision> values) {}
    private final Set<String> checking=new HashSet<>();
    private final Scheduler.EntityTasks tasks;
    private volatile User user;
    private volatile Component display;
    private volatile String language="en_us";
    private volatile PlayerStorage inventory;
    private Location compass;
    void loginSnapshot(boolean enable) {
        api.owner();
        if (enable && inventory==null) inventory=new PlayerStorage(api,(Player)handle);
        if (inventory!=null) inventory.loginSnapshot(enable);
    }
    private volatile boolean connected=true;
    boolean awaitingJoin;
    private boolean loggedOut;
    private volatile Abilities publishedFlight;
    private int flightTick=-1;
    private volatile Grants explicit;
    SenderView(GameApi api,User user,Consumer<String> console) {
        this.api=api;
        this.user=user;
        this.console=console;
        this.id=user==null ? null : user.id();
        this.playedBefore=id!=null && api.host.playedBefore(id);
        this.name=user==null ? "CONSOLE" : user.name();
        handle=user==null ? PluginAccess.proxy(ConsoleCommandSender.class,name,this::call)
                : new PlayerAdapter(this::call);
        tasks=user==null ? null : api.runtime.scheduler.new EntityTasks();
        if (id!=null) language=api.host.language(id);
        base=new PermissibleBase(handle);
        explicit=new Grants(base,Map.of());
        if (handle instanceof PlayerAdapter p) p.initializePermissions(base);
    }
    private PermissibleBase permissions() {
        return handle instanceof PlayerAdapter p ? p.permissionDelegate() : base;
    }
    void update(User next) {
        // Coalesce player lookups on the owner, without sampling for every live getter.
        int tick=api.host.tick();
        if (flightTick!=tick && api.current(id)==handle) {
            flightTick=tick;
            publishFlight();
        }
        updateUser(next);
    }
    private void updateUser(User next) {
        boolean changed=user.op()!=next.op();
        user=next;
        language=api.host.language(id);
        if (changed) recalculate();
    }
    private User live() {
        api.owner();
        if (!connected || id==null) throw new IllegalStateException("Player is offline");
        var data=api.host.user(id);
        if (data==null) throw new IllegalStateException("Player is offline");
        updateUser(data);
        return data;
    }
    void snapshotQuit() {
        api.owner();
        loggedOut=true;
        publishFlight();
    }
    private void publishFlight() {
        Abilities next=null;
        try {
            if (!loggedOut || api.host.user(id)!=null && api.current(id)==handle) next=api.host.abilities(id);
        } catch (Throwable failure) {
            PluginAccess.fatal(failure);
            PluginAccess.LOG.fine("Flight state unavailable: "+failure.getClass().getSimpleName());
        }
        publishedFlight=next;
    }
    private Abilities flightState() {
        var snapshot=publishedFlight;
        if (snapshot!=null && snapshotReader(true)) return snapshot;
        if (!connected && loggedOut && snapshot!=null) { api.owner();return snapshot; }
        live();
        return api.host.abilities(id);
    }
    void detach(Plugin plugin) {
        for (var attachment:List.copyOf(attachments.keySet())) {
            if (attachment.getPlugin()==plugin) attachment.remove();
        }
    }
    void clear() {
        connected=false;
        loginSnapshot(false);
        api.metadata.retire(this);
        if (tasks!=null) tasks.retire();
        for (var attachment:List.copyOf(attachments.keySet())) attachment.remove();
        permissions().clearPermissions();
        attachments.clear();
        explicit=new Grants(null,Map.of());
    }
    private void recalculate() {
        permissions().recalculatePermissions();
        indexAttachments();
    }
    private void removeAttachment(PermissionAttachment attachment) {
        if (attachment==null) throw new IllegalArgumentException("Attachment cannot be null");
        var callback=attachment.getRemovalCallback();
        if (callback==null) { removeFromDelegate(attachment);return; }
        var plugin=attachment.getPlugin();
        // Paper calls the removal hook after unlinking the attachment but
        // before recalculating permissions. Do not let a plugin exception skip
        // that recalculation or the rest of a disable/quit cleanup.
        PermissionRemovedExecutor guarded=removed->{
            removed.setRemovalCallback(callback);
            try {
                PluginAccess.call(plugin,()->{ callback.attachmentRemoved(removed);return null; });
            } catch (Throwable failure) {
                PluginAccess.error(plugin.getName()+" permission removal callback",failure);
            }
        };
        attachment.setRemovalCallback(guarded);
        try { removeFromDelegate(attachment); }
        finally {
            if (attachment.getRemovalCallback()==guarded) attachment.setRemovalCallback(callback);
        }
    }
    private void removeFromDelegate(PermissionAttachment attachment) {
        var current=permissions();
        var original=attachments.get(attachment);
        try {
            // A provider may have transferred the attachment to its new delegate.
            current.removeAttachment(attachment);
        } catch (IllegalArgumentException missing) {
            // Otherwise the original delegate still owns it. A later restoration
            // must not bring a disabled plugin's permission back to life.
            if (original==null || original==current) throw missing;
            original.removeAttachment(attachment);
        }
        attachments.remove(attachment);
        indexAttachments();
    }
    private void indexAttachments() {
        var current=permissions();
        var map=new HashMap<String,Decision>();
        for (var info:current.getEffectivePermissions()) {
            if (info.getAttachment()==null) continue;
            String key=api.host.permissionName(Descriptor.key(info.getPermission()));
            map.merge(key,info.getValue() ? Decision.ALLOW : Decision.DENY,
                    (a,b)->a==Decision.DENY ? a : b);
        }
        explicit=new Grants(current,Map.copyOf(map));
        api.runtime.commandPermissionsChanged(id);
    }
    Decision attachment(String node) {
        if (!connected) return Decision.UNSET;
        var current=permissions();
        if (explicit.owner()!=current) indexAttachments();
        // Plain PermissibleBase includes Bukkit defaults in isPermissionSet.
        // A provider-supplied implementation may additionally expose group grants.
        if (current.getClass()!=PermissibleBase.class && current.isPermissionSet(node))
            return current.hasPermission(node) ? Decision.ALLOW : Decision.DENY;
        return explicit.values().getOrDefault(node,Decision.UNSET);
    }
    private static String key(Object value) { return Descriptor.key(value instanceof Permission p ? p.getName() : (String)value); }
    private boolean snapshotReader(boolean allowTask) {
        return !api.host.primary() && connected && id!=null &&
                (api.runtime.chat.reading() || allowTask && api.runtime.scheduler.inAsyncTask()) &&
                api.runtime.activePlayer(id,(Player)handle);
    }
    private User playerStats() { return snapshotReader(true) ? user : live(); }
    private Set<PermissionAttachmentInfo> effectivePermissions() {
        if (!snapshotReader(true)) { api.owner();return permissions().getEffectivePermissions(); }
        // Only published, explicit Bukkit decisions. Never expose a mutable attachment to a worker.
        var snapshot=explicit;
        if (snapshot.owner()!=permissions() || api.runtime.bus.hasProviders()) return Set.of();
        var result=new HashSet<PermissionAttachmentInfo>();
        snapshot.values().forEach((node,value)->{
            if (!api.host.forgeNode(node))
                result.add(new PermissionAttachmentInfo(handle,node,null,value==Decision.ALLOW));
        });
        return Set.copyOf(result);
    }
    boolean pluginPermission(String key) {
        if (!connected) return false;
        // Reuse the effective check when this declaration is also a Forge node
        // or an alias. The ordinary exported-only case below must not resolve
        // itself. An unresolved alias must deny even with a Bukkit grant.
        if (api.host.nativeRoute(key)) return hasPermission(key);
        var decision=api.runtime.explicitPermission(id,key);
        if (!connected || decision==Decision.DENY) return false;
        return decision==Decision.ALLOW || (permissions().hasPermission(key) && connected);
    }
    private boolean hasPermission(Object permission) {
        if (id==null) return permission instanceof Permission p ? permissions().hasPermission(p) :
                permissions().hasPermission((String)permission);
        if (!connected) return false;
        String original=key(permission);
        if (!api.host.primary()) {
            // Never enter Forge resolvers, arbitrary provider callbacks or a mutable
            // PermissibleBase from a worker. Only use published attachment values
            // and the thread-safe LuckPerms cached delegate for non-Forge queries.
            if (api.host.forgeNode(original) || api.runtime.bus.hasProviders()) return false;
            var delegate=permissions();
            if (delegate!=base && delegate.getClass().getName().equals("me.lucko.luckperms.bukkit.inject.permissible.LuckPermsPermissible"))
                return delegate.hasPermission(original) && connected;
            var grants=explicit;
            return grants.owner()==delegate && grants.values().get(original)==Decision.ALLOW && connected;
        }
        String node=api.host.permissionName(original);
        if (!checking.add(node)) return false;
        try {
            var local=api.runtime.explicitPermission(id,node);
            if (!connected || local==Decision.DENY) return false;
            var forge=api.host.forgePermission(id,node);
            if (!connected || forge==Decision.DENY) return false;
            if (forge==Decision.ALLOW || local==Decision.ALLOW) return true;
            boolean allowed=permission instanceof Permission p && key(p).equals(node) ? permissions().hasPermission(p)
                    : permissions().hasPermission(node);
            return allowed && connected;
        } finally { checking.remove(node); }
    }
    private void message(Component text,boolean action) {
        if (id==null) {
            var line=Messages.plain(text);
            api.send(()->console.accept(line));
        } else {
            var json=Messages.json(text);
            api.send(()->{ if (connected && api.current(id)==handle) api.host.message(id,json,action); });
        }
    }
    private void send(Object[] args,boolean action) {
        for (Object value:args) {
            if (value==ChatMessageType.ACTION_BAR) action=true;
            if (value instanceof String[] lines) {
                for(String s:lines) message(Messages.legacy(s),action);
                return;
            }
            if (value instanceof ComponentLike || value instanceof BaseComponent || value instanceof BaseComponent[] ||
                value instanceof String) {
                message(Messages.component(value),action);
                return;
            }
        }
        throw new IllegalArgumentException("Message is missing");
    }
    private final Player.Spigot spigot=new Player.Spigot() {
        @Override public void sendMessage(BaseComponent c) { message(Messages.component(c),false); }
        @Override public void sendMessage(BaseComponent... c) { message(Messages.component(c),false); }
        @Override public void sendMessage(UUID from,BaseComponent c) { sendMessage(c); }
        @Override public void sendMessage(UUID from,BaseComponent... c) { sendMessage(c); }
        @Override public void sendMessage(ChatMessageType type,BaseComponent c) { message(Messages.component(c),type==ChatMessageType.ACTION_BAR); }
        @Override public void sendMessage(ChatMessageType type,BaseComponent... c) { message(Messages.component(c),type==ChatMessageType.ACTION_BAR); }
        @Override public void sendMessage(ChatMessageType type,UUID from,BaseComponent c) { sendMessage(type,c); }
        @Override public void sendMessage(ChatMessageType type,UUID from,BaseComponent... c) { sendMessage(type,c); }
        @Override public int getPing() { return user.ping(); }
        @Override public InetSocketAddress getRawAddress() { return address(); }
    };
    private Position teleportEvent(Location dest,TeleportCause cause) {
        var from=api.location(live().position());
        var event=new org.bukkit.event.player.PlayerTeleportEvent((Player)handle,from,dest.clone(),cause);
        var target=api.runtime.movementTarget(event,this::activeSession);
        return target!=null && target.validDestination() ? target : null;
    }
    private boolean activeSession() {
        api.owner();
        return connected && api.current(id)==handle && api.host.user(id)!=null;
    }
    private static boolean sameChunk(Position a,Position b) {
        return a.world().equals(b.world()) && Math.floor(a.x()/16)==Math.floor(b.x()/16)
                && Math.floor(a.z()/16)==Math.floor(b.z()/16);
    }
    private CompletableFuture<Boolean> teleportAsync(Location target,TeleportCause cause) {
        // Never retain a plugin's mutable Location across a tick or a thread boundary.
        var snapshot=target.clone();
        return api.requestLoad(answer->{
            if (!activeSession()) return CompletableFuture.completedFuture(false);
            var original=api.position(snapshot);
            return api.host.prepareTeleport(original).thenCompose(loaded->{
                if (!loaded || answer.isDone() || !activeSession()) return CompletableFuture.completedFuture(false);
                var dest=teleportEvent(snapshot,cause);
                if (dest==null || answer.isDone() || !activeSession()) return CompletableFuture.completedFuture(false);
                // An event may redirect to a different dimension or an unloaded
                // chunk. Prepare the new endpoint without firing the event twice.
                var ready=sameChunk(original,dest) ? CompletableFuture.completedFuture(true)
                        : api.host.prepareTeleport(dest);
                return ready.thenApply(ok->{
                    if (!ok || answer.isDone() || !activeSession()) return false;
                    api.host.teleport(id,dest);
                    return true;
                });
            });
        });
    }

    private InetSocketAddress address() { return new InetSocketAddress(user.address(),0); }
    private Object call(Object target,Method m,Object[] a) throws Throwable {
        String method=m.getName();
        switch(method) {
            case "getServer": return api.server;
            case "getName": case "getPlayerListName": return name;
            case "getMetadata": case "hasMetadata": case "removeMetadata": case "setMetadata":
                if (!connected && method.equals("setMetadata")) throw new IllegalStateException("Offline metadata target");
                return api.metadata.access(this,method,a);
            case "getDisplayName": {
                var current=display;
                return current==null ? name :
                        net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection().serialize(current);
            }
            // Chat plugins can update the presentation name asynchronously. This
            // immutable component is session-local and never touches a game object.
            case "setDisplayName": display=a[0]==null ? null : Messages.legacy((String)a[0]);return null;
            case "displayName": {
                var current=display;
                if (a.length==0) return current==null ? Component.text(name) : current;
                display=(Component)a[0];return null;
            }
            case "name": case "playerListName":
                if (a.length==0) return Component.text(name);
                break;
            case "isOp": return id==null || (connected && user.op());
            case "hasPermission": return hasPermission(a[0]);
            case "isPermissionSet": {
                api.owner();
                if (!connected) return false;
                String node=api.host.permissionName(key(a[0]));
                if (id!=null) {
                    var decision=api.runtime.explicitPermission(id,node);
                    if (!connected) return false;
                    if (decision!=Decision.UNSET || api.host.forgeNode(node)) return connected;
                }
                return permissions().isPermissionSet(node) && connected;
            }
            case "addAttachment": {
                api.owner();
                if (!connected) throw new IllegalStateException("Player is offline");
                var current=permissions();
                PermissionAttachment attachment=(PermissionAttachment)PluginAccess.invoke(current,m,a);
                if (attachment!=null) attachments.put(attachment,current);
                indexAttachments();
                return attachment;
            }
            case "removeAttachment":
                api.owner();
                removeAttachment((PermissionAttachment)a[0]);
                return null;
            case "recalculatePermissions":
                api.owner();
                // Paper re-subscribes its parent on every recalculation.
                if (connected) recalculate();
                return null;
            case "getEffectivePermissions": return effectivePermissions();
            case "sendMessage": case "sendRawMessage": case "sendActionBar":
                send(a,method.equals("sendActionBar"));
                return null;
            case "spigot": return spigot;
        }
        if (id==null) return PluginAccess.fallback(target,m,a);
        switch(method) {
            case "getUniqueId": return id;
            case "getPlayerProfile": return Profiles.create(id,name);
            case "hasPlayedBefore": return playedBefore;
            case "getType": return EntityType.PLAYER;
            case "getEntityId": live();return api.host.entityId(id);
            case "getPassengers":
                live();
                return api.host.passengers(id).stream().map(api::entity).map(Objects::requireNonNull).toList();
            case "getPlayer": return connected ? handle : null;
            case "isOnline": case "isConnected": case "isValid": return connected;
            case "getAddress": return address();
            case "getLocale": return language;
            case "locale": return Locale.forLanguageTag(language.replace('_','-'));
            case "getPing": return user.ping();
            case "getScheduler": return tasks;
            case "getScoreboard": { live();return api.teams.board; }
            case "getWorld": return api.world((api.host.primary() ? live() : user).position().world());
            case "getX": return live().position().x();
            case "getY": return live().position().y();
            case "getZ": return live().position().z();
            case "getYaw": return live().position().yaw();
            case "getPitch": return live().position().pitch();
            case "getLocation": {
                var result=api.location((snapshotReader(false) ? user : live()).position());
                if (a.length==0) return result;
                if (a[0]==null) return null;
                Location dest=(Location)a[0];
                dest.setWorld(result.getWorld());
                dest.setX(result.getX());dest.setY(result.getY());dest.setZ(result.getZ());
                dest.setYaw(result.getYaw());dest.setPitch(result.getPitch());
                return dest;
            }
            case "getFlySpeed": live();return api.host.abilities(id).flyingSpeed();
            case "getWalkSpeed": live();return api.host.abilities(id).walkingSpeed();
            case "isFlying": return flightState().flying();
            case "getAllowFlight": return flightState().flight();
            case "setAllowFlight": case "setFlying": case "setWalkSpeed": case "setFlySpeed": {
                live();
                var previous=api.host.abilities(id);
                boolean can=method.equals("setAllowFlight") ? (boolean)a[0] : previous.flight();
                boolean fly=method.equals("setFlying") ? (boolean)a[0] : previous.flying() && can;
                float walk=method.equals("setWalkSpeed") ? (float)a[0] : previous.walkingSpeed();
                float speed=method.equals("setFlySpeed") ? (float)a[0] : previous.flyingSpeed();
                var next=new Abilities(can,fly,walk,speed);
                if (!next.equals(previous)) api.host.abilities(id,next);
                return null;
            }
            case "getBedSpawnLocation": case "getRespawnLocation": {
                live();
                var pos=api.host.bed(id);
                return pos==null ? null : api.location(pos);
            }
            case "setCompassTarget": {
                live();
                var dest=((Location)a[0]).clone();
                dest.checkFinite();
                api.host.compass(id,api.position(dest));
                compass=dest;
                return null;
            }
            case "getCompassTarget": {
                var pos=live().position();
                return compass==null ? api.world(pos.world()).getSpawnLocation() : compass.clone();
            }
            case "getInventory": {
                if (!api.host.primary()) {
                    var storage=inventory;
                    if (connected && storage!=null && storage.snapshotAccess()) return storage.handle;
                }
                live();
                if (inventory==null) inventory=new PlayerStorage(api,(Player)handle);
                return inventory.handle;
            }
            case "getItemInHand": return ((Player)target).getInventory().getItemInMainHand();
            case "setItemInHand": ((Player)target).getInventory().setItemInMainHand((org.bukkit.inventory.ItemStack)a[0]);return null;
            case "updateInventory": live();api.host.inventorySync(id);return null;
            case "isSleeping": live();return api.host.sleeping(id);
            case "isSleepingIgnored": live();return api.host.sleepingIgnored(id);
            case "setSleepingIgnored": {
                if (!activeSession()) throw new IllegalStateException("Player is offline");
                api.host.sleepingIgnored(id,(boolean)a[0]);
                return null;
            }
            case "openInventory": {
                if (!activeSession()) throw new IllegalStateException("Player is offline");
                if (a.length==1 && a[0] instanceof MenuInventory top) return api.menus.open((Player)target,top);
                break;
            }
            case "getItemOnCursor": {
                var nativeView=api.runtime.nativeChest((Player)target);
                return nativeView!=null && nativeView.active() ? nativeView.cursor() : api.menus.cursor((Player)target);
            }
            case "setItemOnCursor":
                if (api.runtime.nativeChest((Player)target)!=null)
                    throw new UnsupportedOperationException("The native cursor snapshot is read-only");
                api.menus.cursor((Player)target,(org.bukkit.inventory.ItemStack)a[0]);return null;
            case "getOpenInventory": {
                if (!activeSession()) throw new IllegalStateException("Player is offline");
                var view=api.runtime.nativeChest((Player)target);
                if (view!=null && view.active()) return view;
                var menu=api.menus.view((Player)target);
                if (menu!=null) return menu;
                break;
            }
            case "closeInventory": {
                if (!activeSession()) throw new IllegalStateException("Player is offline");
                var view=api.runtime.nativeChest((Player)target);
                if (view!=null) view.requestClose();
                else if (!api.menus.close((Player)target)) api.host.closeInventory(id);
                return null;
            }
            case "getHealth": return playerStats().health();
            case "getMaxHealth": live();return api.host.vitals(id).maxHealth();
            case "getSaturation": live();return api.host.vitals(id).saturation();
            case "getExhaustion": live();return api.host.vitals(id).exhaustion();
            case "getExp": live();return api.host.vitals(id).experience();
            case "getTotalExperience": live();return api.host.vitals(id).totalExperience();
            case "setExp": {
                live();
                float value=(float)a[0];
                if (!Float.isFinite(value) || value<0 || value>1)
                    throw new IllegalArgumentException("Experience progress must be between 0 and 1");
                api.host.experienceProgress(id,value);
                return null;
            }
            case "setLevel": case "setTotalExperience": {
                live();
                int value=(int)a[0];
                if (value<0) throw new IllegalArgumentException("Negative experience or level");
                if (method.equals("setLevel")) api.host.experienceLevel(id,value);
                else api.host.totalExperience(id,value);
                return null;
            }
            case "getStatistic": {
                if (a.length!=1 || a[0]!=Statistic.PLAY_ONE_MINUTE) return PluginAccess.fallback(target,m,a);
                live();return api.host.vitals(id).playTicks();
            }
            case "isWhitelisted": live();return api.host.vitals(id).whitelisted();
            case "isBanned": live();return api.host.vitals(id).banned();
            case "getFireTicks": live();return api.host.vitals(id).fireTicks();
            case "getMaximumAir": live();return api.host.vitals(id).maxAir();
            case "getRemainingAir": live();return api.host.vitals(id).air();
            case "setSaturation": live();api.host.saturation(id,(float)a[0]);return null;
            case "setExhaustion": live();api.host.exhaustion(id,(float)a[0]);return null;
            case "setFireTicks": live();api.host.fire(id,(int)a[0]);return null;
            case "setRemainingAir": live();api.host.air(id,(int)a[0]);return null;
            case "getActivePotionEffects": case "getPotionEffect": case "hasPotionEffect":
            case "addPotionEffect": case "addPotionEffects": case "removePotionEffect":
                live();return Effects.invoke(api.host,id,method,a);
            case "isDead": return live().health()<=0;
            case "setOp": {
                boolean value=(boolean)a[0];
                if (live().op()!=value) {
                    api.host.operator(id,value);
                    live();
                }
                return null;
            }
            case "setNoDamageTicks": live();api.host.invulnerableTicks(id,(int)a[0]);return null;
            case "getNoDamageTicks": live();return api.host.invulnerableTicks(id);
            case "isEmpty": live();return !api.host.hasPassengers(id);
            case "isInsideVehicle": live();return api.host.passenger(id);
            case "leaveVehicle": {
                api.owner();
                return connected && api.host.user(id)!=null && api.host.dismount(id);
            }
            case "eject": live();return api.host.eject(id);
            case "getVehicle": {
                if (!connected && loggedOut) { api.owner();return null; }
                live();
                return api.entity(api.host.vehicle(id));
            }
            case "getFallDistance": live();return api.host.fallDistance(id);
            case "setFallDistance": live();api.host.fallDistance(id,(float)a[0]);return null;
            case "getFoodLevel": return playerStats().food();
            case "getLevel": return playerStats().level();
            case "getGameMode": return GameMode.valueOf((api.host.primary() ? live() : user).mode().toUpperCase(Locale.ROOT));
            case "getViewDistance": case "getSendViewDistance": return api.info.view();
            case "getSimulationDistance": return api.info.simulation();
            case "canSee": return !(a[0] instanceof Player p) || p.isOnline();
            case "updateCommands": {
                // Permission changes can queue a refresh beyond this login.
                // There is no command tree to send to a retired connection.
                if (activeSession()) api.host.updateCommands(id);
                return null;
            }
            case "performCommand": return api.dispatch(handle,(String)a[0]);
            case "teleportAsync": {
                var cause=a.length>1 ? Objects.requireNonNull((TeleportCause)a[1]) : TeleportCause.PLUGIN;
                return teleportAsync(Objects.requireNonNull((Location)a[0]),cause);
            }
            case "teleport": {
                Location dest=a[0] instanceof Entity entity ? entity.getLocation() : (Location)a[0];
                if (a.length>2 && java.lang.reflect.Array.getLength(a[2])!=0)
                    throw new UnsupportedOperationException("Relative teleport flags");
                var cause=a.length>1 ? (TeleportCause)a[1] : TeleportCause.PLUGIN;
                var position=teleportEvent(dest,cause);
                if (position==null) return false;
                api.host.teleport(id,position);
                return true;
            }
            case "kick": case "kickPlayer": {
                live();
                var reason=a.length==0 || a[0]==null ? Component.text("Disconnected") : Messages.component(a[0]);
                api.host.kick(id,Messages.json(reason));
                return null;
            }
            case "setGameMode": live();api.host.gameMode(id,((GameMode)a[0]).name().toLowerCase(Locale.ROOT));return null;
            case "setHealth": live();api.host.health(id,(double)a[0]);return null;
            case "setFoodLevel": live();api.host.food(id,(int)a[0]);return null;
            case "giveExp": case "giveExpLevels":
                live();api.host.experience(id,(int)a[0],method.equals("giveExpLevels"));return null;
            default: break;
        }
        return PluginAccess.fallback(target,m,a);
    }
}

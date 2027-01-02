package dev.soil.runtime;

import dev.soil.api.Soil;
import dev.soil.api.Soil.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.bukkit.plugin.Plugin;

/**
 * In-process messages only. The queue carries copied bytes, never a game object or a
 * plugin-defined value. A request is tied to both endpoint lifetimes at submission.
 */
final class Interconnect implements Connector,AutoCloseable {
    private static final int MAX_REQUESTS=1024, MAX_QUEUED_BYTES=4*1024*1024;
    private static final int MAX_PER_TICK=64, MAX_DEPTH=16, MAX_DEFERRED=64;
    private static final long TIMEOUT=TimeUnit.SECONDS.toNanos(30);
    private final PluginRuntime runtime;
    private final Map<String,Port> ports=new LinkedHashMap<>();
    private final Map<String,Route> routes=new HashMap<>();
    private final Set<String> stack=new HashSet<>();
    private final List<Source> providers=new ArrayList<>();
    private final Set<Rule<BlockClick>> clickRules=new LinkedHashSet<>();
    private final Set<Rule<BlockChange>> changeRules=new LinkedHashSet<>();
    private final ArrayDeque<Pending<?>> pending=new ArrayDeque<>();
    private final List<Deferred> waiting=new ArrayList<>();
    private int bytes;
    private boolean quiescing;
    private long generation;
    private volatile boolean hasProviders;
    boolean hasProviders() { return hasProviders; }
    private Subscription binding;
    private boolean closed;
    private record Route(Port port,Handler handler,AsyncHandler async) {}
    // A provider can unsubscribe another provider while checking a node.
    // An iteration snapshot may outlive that registration, even if the very
    // same callback is installed again before the next query.
    private final class Source implements Subscription {
        final Port port;
        final PermissionSource source;
        boolean active=true;
        Source(Port port,PermissionSource source) { this.port=port;this.source=source; }
        @Override public void close() {
            runtime.owner();
            if (!active) return;
            active=false;
            providers.remove(this);
            hasProviders=!providers.isEmpty();
        }
    }
    // Use registration identity, so close/re-register during dispatch cannot
    // revive an entry in the snapshot currently being visited.
    private final class Rule<T> implements Subscription {
        final Port port;
        final Set<Rule<T>> rules;
        final java.util.function.Predicate<T> rule;
        Rule(Port port,Set<Rule<T>> rules,java.util.function.Predicate<T> rule) {
            this.port=port;this.rules=rules;this.rule=Objects.requireNonNull(rule);
        }
        @Override public void close() {
            runtime.owner();
            rules.remove(this);
        }
    }
    @FunctionalInterface private interface Action<T> { void run(CompletableFuture<T> result) throws Exception; }
    private record Deferred(Port sender,Route route,CompletableFuture<byte[]> target,CompletableFuture<byte[]> response,
                            long deadline,Menus.Binding menu) {
        Pending<byte[]> delivery(long generation,boolean timedOut) {
            return new Pending<>(sender,route,Soil.MAX_BYTES,target,generation,menu,out->{
                if (timedOut) out.completeExceptionally(new TimeoutException("Soil channel response timed out"));
                else response.whenComplete((value,error)->{
                    if (error!=null) out.completeExceptionally(error); else out.complete(value);
                });
            });
        }
    }
    private record Pending<T>(Port sender,Route route,int cost,CompletableFuture<T> result,long generation,
                              Menus.Binding menu,Action<T> action) {
        void dispatch() {
            withSender(out->{
                sender.check();
                if (sender.current(menu)) action.run(out);
                else out.cancel(false);
            });
        }
        void cancel() { withSender(out->out.cancel(false)); }
        private void withSender(Action<T> task) {
            try {
                PluginAccess.call(sender.loader,()->{
                    // Inline continuations must see the sender's loader on every outcome.
                    try { task.run(result); }
                    catch(Throwable failure) {
                        // A synchronous handler can retire its window, then fail before returning a reply.
                        if (menu!=null && !sender.current(menu)) result.cancel(false);
                        else result.completeExceptionally(failure);
                        PluginAccess.fatal(failure);
                    }
                    return null;
                });
            } catch(Exception failure) {
                result.completeExceptionally(failure);
            }
        }
    }
    Interconnect(PluginRuntime runtime) { this.runtime=runtime; }
    void open() { binding=Soil.attach(this); }
    @Override public Endpoint plugin(Object instance) {
        runtime.owner();
        if (!(instance instanceof Plugin p) || !runtime.isPluginEnabled(p))
            throw new IllegalStateException("Connect from onEnable or later with your plugin instance");
        return port("plugin:"+Descriptor.key(p.getName()),p);
    }
    @Override public Endpoint mod(String id) {
        runtime.owner();
        if (!id.matches("[a-z][a-z0-9_]{1,63}") || !runtime.host.loadedMod(id))
            throw new IllegalArgumentException("Unknown Forge mod "+id);
        return port("mod:"+id,null);
    }
    private Port port(String id,Plugin p) {
        if (closed) throw new IllegalStateException("Server stopped");
        return ports.computeIfAbsent(id,key->new Port(key,p));
    }
    private static void size(byte[] data) {
        Objects.requireNonNull(data,"data");
        if (data.length>Soil.MAX_BYTES) throw new IllegalArgumentException("Message exceeds "+Soil.MAX_BYTES+" bytes");
    }
    private static void destination(String address) {
        if (address==null || address.length()>198 || !address.matches("(?:mod|plugin):[a-z0-9_.-]{1,96}/[a-z0-9_./-]{1,96}"))
            throw new IllegalArgumentException("Expected mod:id/channel or plugin:name/channel");
    }
    private final class Port implements Endpoint {
        final String id;
        final Plugin plugin;
        final ClassLoader loader;
        volatile boolean active=true;
        Port(String id,Plugin plugin) {
            this.id=id;this.plugin=plugin;
            loader=plugin==null ? Soil.class.getClassLoader() : plugin.getClass().getClassLoader();
        }
        private void check() { if (!active) throw new IllegalStateException("Endpoint is closed: "+id); }
        public String address() { return id; }
        public List<Channel> channels() {
            runtime.owner();
            check();
            return routes.entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(e->new Channel(e.getKey(),e.getValue().async!=null)).toList();
        }
        public List<PermissionLink> permissionLinks() {
            runtime.owner();
            check();
            return runtime.host.permissionLinks();
        }
        public Subscription listen(String channel,Handler handler) {
            return register(channel,new Route(this,Objects.requireNonNull(handler),null));
        }
        public Subscription listenAsync(String channel,AsyncHandler handler) {
            return register(channel,new Route(this,null,Objects.requireNonNull(handler)));
        }
        private Subscription register(String channel,Route route) {
            runtime.owner();
            check();
            Objects.requireNonNull(channel);
            String key=id+"/"+channel;
            destination(key);
            synchronized(pending) {
                if (routes.putIfAbsent(key,route)!=null) throw new IllegalStateException("Duplicate channel "+key);
            }
            return ()->{
                runtime.owner();
                // A handler can be re-registered after close. A stale subscription
                // must not revoke a later registration of the same Java object.
                synchronized(pending) { if (routes.get(key)==route) routes.remove(key); }
                cancel(q->q.route==route);
            };
        }
        public byte[] call(String address,byte[] data) throws Exception {
            runtime.owner();
            check();
            destination(address);
            size(data);
            Route route=routes.get(address);
            if (route==null) throw new NoSuchElementException("No channel "+address);
            if (route.async!=null) throw new IllegalStateException("Use request() for asynchronous channel "+address);
            return invoke(this,address,route,data.clone());
        }
        public CompletableFuture<byte[]> request(String address,byte[] data) {
            return submit(address,data,null);
        }
        private boolean current(Menus.Binding menu) {
            return menu==null || runtime.api.menus.current(menu);
        }
        public CompletableFuture<byte[]> requestForMenu(UUID player,String address,byte[] data) {
            runtime.owner();
            var menu=runtime.api.menus.bind(Objects.requireNonNull(player),plugin);
            if (menu==null)
                return CompletableFuture.failedFuture(new IllegalStateException("No active menu owned by "+id));
            return submit(address,data,menu);
        }
        private CompletableFuture<byte[]> submit(String address,byte[] data,Menus.Binding menu) {
            destination(address);
            size(data);
            synchronized(pending) {
                if (!active || closed || quiescing) return CompletableFuture.failedFuture(new IllegalStateException("Closed endpoint "+id));
                Route route=routes.get(address);
                if (route==null || !route.port.active)
                    return CompletableFuture.failedFuture(new NoSuchElementException("No channel "+address));
                if (pending.size()+waiting.size()>=MAX_REQUESTS || bytes+data.length>MAX_QUEUED_BYTES)
                    return CompletableFuture.failedFuture(new RejectedExecutionException("Soil message queue is full"));
                var result=new CompletableFuture<byte[]>();
                var snapshot=data.clone();
                pending.add(new Pending<>(this,route,data.length,result,generation,menu,out->{
                    if (route.async==null) {
                        byte[] reply;
                        try { reply=invoke(this,address,route,snapshot); }
                        catch (Error failure) {
                            // Fatal errors bypass invoke's ordinary reply check.
                            if (!liveReply(this,address,route)) out.cancel(false);
                            throw failure;
                        }
                        // A synchronous handler can close its own source window after dequeue.
                        if (current(menu)) out.complete(reply); else out.cancel(false);
                    } else defer(this,address,route,snapshot,out,menu);
                }));
                bytes+=data.length;
                return result;
            }
        }
        public CompletableFuture<Boolean> hasPermissionAsync(UUID player,String node) {
            Objects.requireNonNull(player,"player");
            if (node==null || node.isBlank() || node.length()>256) throw new IllegalArgumentException("Invalid permission name");
            int cost=node.length()*2;
            synchronized(pending) {
                if (!active || closed || quiescing) return CompletableFuture.failedFuture(new IllegalStateException("Closed endpoint "+id));
                if (pending.size()+waiting.size()>=MAX_REQUESTS || bytes+cost>MAX_QUEUED_BYTES)
                    return CompletableFuture.failedFuture(new RejectedExecutionException("Soil message queue is full"));
                var result=new CompletableFuture<Boolean>();
                pending.add(new Pending<>(this,null,cost,result,generation,null,out->{
                    boolean allowed=hasPermission(player,node);
                    // A provider can disable the requester during this lookup.
                    if (active) out.complete(allowed); else out.cancel(false);
                }));
                bytes+=cost;
                return result;
            }
        }
        public boolean hasPermission(UUID player,String node) {
            runtime.owner();
            check();
            var p=runtime.api.player(player);
            return p!=null && p.hasPermission(node) && active;
        }
        public Decision explicitPermission(UUID player,String node) {
            runtime.owner();
            check();
            var decision=runtime.explicitPermission(player,node);
            return active ? decision : Decision.DENY;
        }
        public Subscription denyBlockClicksWhen(java.util.function.Predicate<BlockClick> rule) {
            runtime.owner();
            check();
            var entry=new Rule<>(this,clickRules,rule);
            clickRules.add(entry);
            return entry;
        }
        public Subscription denyBlockChangesWhen(java.util.function.Predicate<BlockChange> rule) {
            runtime.owner();
            check();
            var entry=new Rule<>(this,changeRules,rule);
            changeRules.add(entry);
            return entry;
        }
        public Subscription permissions(PermissionSource provider) {
            runtime.owner();
            check();
            var source=new Source(this,Objects.requireNonNull(provider));
            hasProviders=true;
            providers.add(source);
            return source;
        }
    }
    boolean hasClickRules() { return !clickRules.isEmpty(); }
    boolean hasChangeRules() { return !changeRules.isEmpty(); }
    boolean denied(BlockClick click,BooleanSupplier live) { return denied(clickRules,click,"block click",live); }
    boolean denied(BlockChange change,BooleanSupplier live) { return denied(changeRules,change,"block change",live); }
    private <T> boolean denied(Set<Rule<T>> rules,T input,String operation,BooleanSupplier live) {
        runtime.owner();
        for (var entry:List.copyOf(rules)) {
            if (!entry.port.active || !rules.contains(entry)) continue;
            if (entry.port.plugin!=null && runtime.listenerCycle(entry.port.plugin)<0) continue;
            if (!live.getAsBoolean()) return true;
            try {
                if (PluginAccess.call(entry.port.loader,()->entry.rule.test(input))) return true;
            } catch (Throwable t) {
                PluginAccess.error(entry.port.id+" "+operation+" rule",t);
                return true;
            }
        }
        return false;
    }
    Decision explicit(UUID player,String node) {
        if (providers.isEmpty()) return Decision.UNSET;
        var snapshot=providers.toArray(Source[]::new);
        int grants=0;
        for (var provider:snapshot) {
            if (!provider.active || !provider.port.active) continue;
            try {
                Decision next=Objects.requireNonNull(PluginAccess.call(provider.port.loader,
                    ()->provider.source.check(player,node)));
                if (next==Decision.DENY) return next;
                if (next==Decision.ALLOW) snapshot[grants++]=provider;
            } catch (Throwable t) {
                PluginAccess.error(provider.port.id+" permission provider",t);
                return Decision.DENY;
            }
        }
        // A later callback can withdraw a grant already seen in this query.
        for (int i=0;i<grants;i++) {
            var source=snapshot[i];
            if (source.active && source.port.active) return Decision.ALLOW;
        }
        return Decision.UNSET;
    }
    private boolean liveReply(Port sender,String address,Route route) {
        return sender.active && route.port.active && routes.get(address)==route;
    }
    private void checkReply(Port sender,String address,Route route) {
        if (!liveReply(sender,address,route)) throw new CancellationException("Channel closed "+address);
    }
    private byte[] invoke(Port sender,String address,Route route,byte[] data) throws Exception {
        sender.check();
        route.port.check();
        if (routes.get(address)!=route) throw new CancellationException("Channel closed "+address);
        if (stack.size()>=MAX_DEPTH || !stack.add(address)) throw new IllegalStateException("Recursive channel "+address);
        try {
            byte[] result;
            try { result=PluginAccess.call(route.port.loader,()->route.handler.handle(sender.id,data)); }
            catch (Throwable failure) {
                PluginAccess.fatal(failure);
                checkReply(sender,address,route);
                throw failure;
            }
            checkReply(sender,address,route);
            size(result);
            return result.clone();
        } finally { stack.remove(address); }
    }
    private void defer(Port sender,String address,Route route,byte[] request,CompletableFuture<byte[]> result,
                       Menus.Binding menu) throws Exception {
        sender.check();
        route.port.check();
        if (routes.get(address)!=route) throw new CancellationException("Channel closed "+address);
        var response=new CompletableFuture<byte[]>();
        long deadline=System.nanoTime()+TIMEOUT;
        var ticket=new Deferred(sender,route,result,response,deadline,menu);
        synchronized(pending) {
            if (waiting.size()>=MAX_DEFERRED || pending.size()+waiting.size()>=MAX_REQUESTS ||
                    bytes+Soil.MAX_BYTES>MAX_QUEUED_BYTES)
                throw new RejectedExecutionException("Too many outstanding Soil responses");
            // Reserve the maximum reply size until the owner delivers or cancels it.
            bytes+=Soil.MAX_BYTES;
            waiting.add(ticket);
        }
        try {
            var stage=PluginAccess.call(route.port.loader,()->route.async.handle(sender.id,request));
            // Capture only the response mailbox in the external stage. A never-ending
            // worker must not retain the plugin, caller or the original request here.
            Objects.requireNonNull(stage,"handler stage").whenComplete((data,error)->accept(response,deadline,data,error));
        } catch(Throwable e) {
            synchronized(pending) { if (waiting.remove(ticket)) bytes-=Soil.MAX_BYTES; }
            response.cancel(false);
            throw e;
        }
    }
    private static void accept(CompletableFuture<byte[]> response,long deadline,byte[] data,Throwable error) {
        if (response.isDone()) return;
        if (System.nanoTime()-deadline>=0) {
            response.completeExceptionally(new TimeoutException("Soil channel response timed out"));
            return;
        }
        if (error!=null) { response.completeExceptionally(error);return; }
        try { size(data); response.complete(data.clone()); }
        catch(RuntimeException e) { response.completeExceptionally(e); }
    }
    int beginTick() { return beginTick(System.nanoTime()); }
    int beginTick(long now) {
        synchronized(pending) {
            if (!waiting.isEmpty()) {
                for (var it=waiting.iterator();it.hasNext();) {
                    Deferred d=it.next();
                    if (d.target.isDone()) { d.response.cancel(false);bytes-=Soil.MAX_BYTES;it.remove();continue; }
                    boolean timedOut=!d.response.isDone() && now-d.deadline>=0;
                    if (!timedOut && !d.response.isDone()) continue;
                    if (timedOut) d.response.cancel(false);
                    pending.add(d.delivery(generation,timedOut));
                    it.remove();
                }
            }
            generation++;
            return Math.min(pending.size(),MAX_PER_TICK);
        }
    }
    void drain(int count) {
        if (count==0) return;
        long start=System.nanoTime();
        while (count-->0) {
            Pending<?> q;
            synchronized(pending) {
                // Cancellations in callbacks can shrink the queue below the original
                // count. A message submitted during this tick must still wait.
                q=pending.peek();
                if (q==null || q.generation==generation) break;
                pending.remove();
                bytes-=q.cost;
            }
            if (!q.result.isDone()) q.dispatch();
            if (System.nanoTime()-start>=2_000_000L) break;
        }
    }
    void cancelMenu(Menus.Binding menu) {
        runtime.owner();
        Objects.requireNonNull(menu);
        cancel(q->q.menu==menu);
    }
    private void cancel(java.util.function.Predicate<Pending<?>> match) {
        var cancelled=new ArrayList<Pending<?>>();
        synchronized(pending) {
            waiting.removeIf(d->{
                var delivery=d.delivery(generation,false);
                if (!match.test(delivery)) return false;
                d.response.cancel(false);
                bytes-=Soil.MAX_BYTES;
                cancelled.add(delivery);
                return true;
            });
            pending.removeIf(q->{
                if (!match.test(q)) return false;
                bytes-=q.cost;
                cancelled.add(q);
                return true;
            });
        }
        for (var q:cancelled) q.cancel();
    }
    private boolean idleLocked() { return pending.isEmpty() && waiting.isEmpty() && bytes==0; }
    boolean channelsIdle() {
        runtime.owner();
        synchronized(pending) { return idleLocked(); }
    }
    // At the final owner-thread stop decision, exclude worker submissions
    // in the same critical section as the last queue check.
    boolean tryQuiesce() {
        runtime.owner();
        synchronized(pending) {
            if (closed || quiescing || !idleLocked()) return false;
            quiescing=true;
            return true;
        }
    }
    void resumeChannels() {
        runtime.owner();
        synchronized(pending) { if (!closed) quiescing=false; }
    }
    List<String> status() {
        runtime.owner();
        var info=new ArrayList<String>();
        synchronized(pending) {
            info.add("Soil channels="+routes.size()+" endpoints="+ports.size()+" providers="+providers.size()+
                    " pending="+pending.size()+"/"+MAX_REQUESTS+" deferred="+waiting.size()+"/"+MAX_DEFERRED+
                    " bytes="+bytes+"/"+MAX_QUEUED_BYTES);
            routes.keySet().stream().sorted().limit(64).forEach(name->info.add("  "+name));
            if (routes.size()>64) info.add("  ... "+(routes.size()-64)+" more");
        }
        return info;
    }
    void disable(Plugin p) {
        var port=ports.remove("plugin:"+Descriptor.key(p.getName()));
        if (port!=null) retire(port);
    }
    private void retire(Port port) {
        synchronized(pending) {
            port.active=false;
            routes.values().removeIf(r->r.port==port);
        }
        providers.removeIf(source->source.port==port);
        clickRules.removeIf(entry->entry.port==port);
        changeRules.removeIf(entry->entry.port==port);
        hasProviders=!providers.isEmpty();
        cancel(q->q.sender==port || (q.route!=null && q.route.port==port));
    }
    public void close() {
        synchronized(pending) { closed=true; }
        if (binding!=null) binding.close();
        for (var port:List.copyOf(ports.values())) retire(port);
        ports.clear();
    }
}

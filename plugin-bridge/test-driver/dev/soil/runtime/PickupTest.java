package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;

/** Exercise both pickup events in InteractionTest's live plugin and player session. */
@SuppressWarnings("deprecation")
final class PickupTest {
    private final BridgeTest host;
    private final PluginRuntime runtime;
    private final Plugin plugin;
    private final Pickup request;
    private final Listener playerListener=new Listener(){},entityListener=new Listener(){};
    private Consumer<PlayerPickupItemEvent> onPlayer;
    private Consumer<EntityPickupItemEvent> onEntity;
    private record Visit(String stage,LivingEntity picker,Item item,int remaining,int delay,
                         UUID owner,UUID thrower,boolean detached) {}
    private final List<Visit> visits=new ArrayList<>();

    static void run(BridgeTest host,PluginRuntime runtime) {
        new PickupTest(host,runtime).exercise();
    }
    private PickupTest(BridgeTest host,PluginRuntime runtime) {
        this.host=host;
        this.runtime=runtime;
        plugin=Objects.requireNonNull(runtime.getPlugin("SoilWelcome"));
        var pos=new Position("minecraft:overworld",0.25,70,-0.5,0,0);
        var drop=new EntityInfo(new UUID(0,41),"minecraft:item",41,pos,null,0,0.125,0);
        request=new Pickup(host.user,drop,new StackData("minecraft:diamond",5,""),2,0,host.user,new UUID(0,42));
    }
    private void observe(String stage,LivingEntity picker,Item item,int remaining) {
        var copy=item.getItemStack();
        boolean exact=copy.getType()==Material.DIAMOND && copy.getAmount()==request.stack().amount();
        copy.setAmount(1);
        var fresh=item.getItemStack();
        visits.add(new Visit(stage,picker,item,remaining,item.getPickupDelay(),item.getOwner(),item.getThrower(),
                exact && fresh!=copy && fresh.getType()==Material.DIAMOND && fresh.getAmount()==request.stack().amount()));
    }
    private static boolean retired(Item item) {
        return BridgeTest.rejectsSession(item::getItemStack) && BridgeTest.rejectsSession(item::getPickupDelay) &&
                BridgeTest.rejectsSession(()->item.setPickupDelay(1));
    }
    private List<Visit> fire(Consumer<PlayerPickupItemEvent> first,Consumer<EntityPickupItemEvent> second,
                             boolean cancelled,int delay,String... stages) {
        return fire(null,first,second,cancelled,delay,stages);
    }
    private List<Visit> fire(BooleanSupplier stillCurrent,Consumer<PlayerPickupItemEvent> first,
                             Consumer<EntityPickupItemEvent> second,boolean cancelled,int delay,String... stages) {
        var player=Objects.requireNonNull(Bukkit.getPlayer(host.user));
        visits.clear();
        onPlayer=first;
        onEntity=second;
        PickupResult result;
        try { result=stillCurrent==null ? runtime.pickup(request) : runtime.pickup(request,stillCurrent); }
        finally { onPlayer=null;onEntity=null; }
        // The event manager isolates listener exceptions. Assert all outcomes after dispatch.
        host.require(result.cancelled()==cancelled && result.delay()==delay,"pickup result "+result+" for "+List.of(stages));
        host.require(visits.stream().map(Visit::stage).toList().equals(List.of(stages)),"pickup event order and count");
        for (var visit:visits) {
            host.require(visit.picker()==player && visit.item()==visits.get(0).item() && visit.remaining()==request.remaining(),
                    "one picker and item, with the uncollected count separate");
            host.require(visit.detached() && request.owner().equals(visit.owner()) && request.thrower().equals(visit.thrower()),
                    "detached proposed stack and distinct owner and thrower");
        }
        host.require(retired(visits.get(0).item()),"pickup item expires at the end of dispatch");
        return List.copyOf(visits);
    }
    private void allowed() { fire(null,null,false,0,"player","entity"); }
    private void staleSnapshot() {
        boolean[] current={true};
        var checks=new ArrayList<Boolean>();
        BooleanSupplier valid=()->{checks.add(current[0]);return current[0];};
        fire(valid,e->current[0]=false,null,true,0,"player");
        host.require(checks.contains(false),"native snapshot checked again after the player listener");
        current[0]=true;
        fire(valid,null,null,false,0,"player","entity");
    }
    private void registrations(Class<? extends Event> type,boolean replace) {
        var low=new Listener(){};
        var high=new Listener(){};
        var calls=new ArrayList<String>();
        EventExecutor callback=(listener,event)->calls.add("high");
        // Reuse both the listener and executor. Only the registration identity changes.
        Runnable register=()->runtime.registerEvent(type,high,EventPriority.HIGH,callback,plugin);
        try {
            register.run();
            allowed();
            host.require(calls.equals(List.of("high")),"live HIGH listener for "+type.getSimpleName());
            calls.clear();
            runtime.registerEvent(type,low,EventPriority.LOWEST,(listener,event)->{
                HandlerList.unregisterAll(low);
                HandlerList.unregisterAll(high);
                if (replace) register.run();
                calls.add("low");
            },plugin);
            allowed();
            host.require(calls.equals(List.of("low")),"skip retired HIGH registration during "+type.getSimpleName());
            if (!replace) {
                allowed();
                host.require(calls.equals(List.of("low")),"removed HIGH listener stays absent");
                register.run();
            }
            allowed();
            host.require(calls.equals(List.of("low","high")),"replacement runs once on the next "+type.getSimpleName());
        } finally {
            HandlerList.unregisterAll(low);
            HandlerList.unregisterAll(high);
        }
    }
    private void transitions() {
        var player=Bukkit.getPlayer(host.user);
        var invalidated=new ArrayList<Boolean>();
        fire(e->{
            runtime.changedWorld(host.user,"minecraft:the_nether");
            invalidated.add(retired(e.getItem()));
        },null,true,0,"player");
        allowed();
        fire(null,e->{
            runtime.respawn(host.user);
            invalidated.add(retired(e.getItem()));
        },true,0,"player","entity");
        host.require(invalidated.equals(List.of(true,true)) && runtime.api.current(host.user)==player,
                "world change and respawn retire the pickup immediately within the same login");
        allowed();
    }
    private void interrupt(boolean legacy,Consumer<Cancellable> action) {
        if (legacy) fire(action::accept,null,true,0,"player");
        else fire(null,action::accept,true,0,"player","entity");
    }
    private void monitorLifetime(boolean legacy) {
        var type=legacy ? PlayerPickupItemEvent.class : EntityPickupItemEvent.class;
        var monitor=new Listener(){};
        var seen=new ArrayList<Boolean>();
        try {
            // Record delivery without touching the item. A retired getter would throw inside the listener.
            runtime.registerEvent(type,monitor,EventPriority.MONITOR,
                    (listener,event)->seen.add(((Cancellable)event).isCancelled()),plugin);
            interrupt(legacy,e->e.setCancelled(true));
            host.require(seen.equals(List.of(true)),"ordinary pickup cancellation reaches MONITOR for "+type.getSimpleName());
            for (var change:List.of("world change","respawn","reconnect")) {
                seen.clear();
                var previous=Bukkit.getPlayer(host.user);
                interrupt(legacy,e->{
                    var item=e instanceof PlayerPickupItemEvent first ? first.getItem() : ((EntityPickupItemEvent)e).getItem();
                    item.setPickupDelay(32767);
                    switch (change) {
                        case "world change" -> runtime.changedWorld(host.user,"minecraft:the_nether");
                        case "respawn" -> runtime.respawn(host.user);
                        case "reconnect" -> {
                            runtime.quit(host.user);
                            Bukkit.getPlayer(host.user);
                        }
                    }
                });
                var context=type.getSimpleName()+" after "+change;
                host.require(seen.isEmpty(),"retired pickup reached same-list MONITOR in "+context);
                var current=runtime.api.current(host.user);
                host.require(current!=null && (change.equals("reconnect") ? current!=previous : current==previous),
                        "unexpected pickup session in "+context);
                allowed();
                host.require(seen.equals(List.of(false)),"fresh pickup missing at MONITOR in "+context);
            }
        } finally { HandlerList.unregisterAll(monitor); }
    }
    private void decisions() {
        var rejected=new ArrayList<Integer>();
        var stages=fire(e->{
            var item=e.getItem();
            item.setPickupDelay(32767);
            for (int invalid:List.of(-1,32768)) {
                try { item.setPickupDelay(invalid); }
                catch (IllegalArgumentException expected) { rejected.add(item.getPickupDelay()); }
            }
        },e->e.getItem().setPickupDelay(0),false,0,"player","entity");
        host.require(stages.get(0).delay()==0 && stages.get(1).delay()==32767 && rejected.equals(List.of(32767,32767)),
                "both delay bounds are legal and invalid writes preserve the previous delay");
        fire(e->{e.getItem().setPickupDelay(13);e.setCancelled(true);},null,true,13,"player");
        fire(null,e->{e.getItem().setPickupDelay(17);e.setCancelled(true);},true,17,"player","entity");
        var later=new Listener(){};
        var restored=new ArrayList<String>();
        try {
            for (var type:List.of(PlayerPickupItemEvent.class,EntityPickupItemEvent.class))
                runtime.registerEvent(type,later,EventPriority.HIGH,(listener,event)->{
                    var decision=(Cancellable)event;
                    if (decision.isCancelled()) restored.add(event.getEventName());
                    decision.setCancelled(false);
                },plugin);
            fire(e->e.setCancelled(true),e->e.setCancelled(true),false,0,"player","entity");
            host.require(restored.equals(List.of("PlayerPickupItemEvent","EntityPickupItemEvent")),
                    "a later listener may undo either cancellation before its stage ends");
        } finally { HandlerList.unregisterAll(later); }
    }
    private void failure(boolean first) {
        var injected=new IllegalStateException("expected pickup listener failure");
        var logged=new ArrayList<String>();
        var previous=PluginAccess.LOG.getFilter();
        PluginAccess.LOG.setFilter(record->{
            if (record.getThrown()==null || PluginAccess.root(record.getThrown())!=injected)
                return previous==null || previous.isLoggable(record);
            logged.add(record.getMessage());
            return false;
        });
        try {
            if (first) fire(e->{throw injected;},null,true,0,"player");
            else fire(null,e->{throw injected;},true,0,"player","entity");
        } finally { PluginAccess.LOG.setFilter(previous); }
        var event=first ? "PlayerPickupItemEvent" : "EntityPickupItemEvent";
        host.require(logged.size()==1 && logged.get(0).contains(plugin.getName()+" "+event),"pickup failure attributed to its listener");
        allowed();
    }
    private void sessions() {
        var nested=new ArrayList<Boolean>();
        fire(e->nested.add(runtime.pickup(request).cancelled()),e->nested.add(runtime.pickup(request).cancelled()),
                false,0,"player","entity");
        host.require(nested.equals(List.of(true,true)),"nested pickup denied in each stage without redispatch");
        allowed();
        var previous=Bukkit.getPlayer(host.user);
        var invalidated=new ArrayList<Boolean>();
        var old=fire(e->{
            runtime.quit(host.user);
            var replacement=Bukkit.getPlayer(host.user);
            invalidated.add(replacement!=null && replacement!=previous && retired(e.getItem()));
        },null,true,0,"player").get(0).item();
        host.require(!previous.isOnline() && invalidated.equals(List.of(true)),"same UUID cannot revive the old pickup");
        fire(e->invalidated.add(e.getItem()!=old && retired(old)),null,false,0,"player","entity");
        fire(null,e->{
            runtime.quit(host.user);
            invalidated.add(retired(e.getItem()));
        },true,0,"player","entity");
        host.require(invalidated.equals(List.of(true,true,true)) && runtime.api.current(host.user)==null,
                "quit immediately retires the item and pickup cannot recreate a session");
        allowed();
    }
    private void exercise() {
        host.require(!runtime.interestedInPickup(),"no pickup hooks before registration");
        try {
            runtime.registerEvent(PlayerPickupItemEvent.class,playerListener,EventPriority.NORMAL,(listener,event)->{
                var e=(PlayerPickupItemEvent)event;
                observe("player",e.getPlayer(),e.getItem(),e.getRemaining());
                // Consume once so a missing recursion guard is reported as an extra dispatch.
                var callback=onPlayer;onPlayer=null;
                if (callback!=null) callback.accept(e);
            },plugin);
            host.require(runtime.interestedInPickup(),"legacy pickup listener alone activates delivery");
            fire(null,null,false,0,"player");
            runtime.registerEvent(EntityPickupItemEvent.class,entityListener,EventPriority.NORMAL,(listener,event)->{
                var e=(EntityPickupItemEvent)event;
                observe("entity",e.getEntity(),e.getItem(),e.getRemaining());
                var callback=onEntity;onEntity=null;
                if (callback!=null) callback.accept(e);
            },plugin);
            decisions();
            staleSnapshot();
            for (var type:List.of(PlayerPickupItemEvent.class,EntityPickupItemEvent.class)) {
                registrations(type,false);
                registrations(type,true);
            }
            transitions();
            monitorLifetime(true);
            monitorLifetime(false);
            failure(true);
            failure(false);
            sessions();
            HandlerList.unregisterAll(playerListener);
            host.require(runtime.interestedInPickup(),"entity pickup listener alone activates delivery");
            fire(null,null,false,0,"entity");
        } finally {
            HandlerList.unregisterAll(playerListener);
            HandlerList.unregisterAll(entityListener);
        }
        host.require(!runtime.interestedInPickup(),"pickup fast path restored after cleanup");
    }
}

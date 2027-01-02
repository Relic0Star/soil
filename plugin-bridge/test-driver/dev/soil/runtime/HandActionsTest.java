package dev.soil.runtime;

import dev.soil.contract.Bridge.HandSwap;
import dev.soil.contract.Bridge.StackData;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/** Hotbar decisions run before removal, swapping hands or changing the selected slot. */
final class HandActionsTest implements Listener {
    private static final List<Class<? extends PlayerEvent>> ACTIONS=List.of(
            PlayerDropItemEvent.class,PlayerSwapHandItemsEvent.class,PlayerItemHeldEvent.class);
    private static final StackData HELD=new StackData("minecraft:diamond",7,"{soil:41s}");
    private static final StackData ONE=new StackData(HELD.key(),1,HELD.tag());
    private static final StackData OTHER=new StackData("minecraft:feather",3,"{soil:42s}");
    private static final HandSwap ORIGINAL=new HandSwap(HELD,OTHER),SWAP=new HandSwap(OTHER,HELD);
    private final BridgeTest host;
    private final PluginRuntime runtime;
    private final Plugin plugin;
    private record Seen(PlayerEvent event,boolean cancelled,HandSwap live,int selected) {}
    private final List<Seen> seen=new ArrayList<>();
    private final Map<Event,Boolean> monitored=new IdentityHashMap<>();
    private Consumer<PlayerEvent> next;

    static void run(BridgeTest host,PluginRuntime runtime) {
        new HandActionsTest(host,runtime).exercise();
    }
    private HandActionsTest(BridgeTest host,PluginRuntime runtime) {
        this.host=host;
        this.runtime=runtime;
        plugin=Objects.requireNonNull(runtime.getPlugin("SoilWelcome"));
    }
    private HandSwap held() { return new HandSwap(host.item(host.user,0),host.item(host.user,40)); }
    private void register() {
        for (var type:ACTIONS) {
            if (type==PlayerItemHeldEvent.class)
                host.require(!runtime.interestedInHeld(host.user),"drop and swap listeners do not activate slot changes");
            runtime.registerEvent(type,this,EventPriority.NORMAL,(listener,event)->{
                var e=(PlayerEvent)event;
                var inv=e.getPlayer().getInventory();
                var live=new HandSwap(runtime.api.encode(inv.getItemInMainHand()),runtime.api.encode(inv.getItemInOffHand()));
                seen.add(new Seen(e,((Cancellable)e).isCancelled(),live,inv.getHeldItemSlot()));
                // An unexpected recursive dispatch should fail the count without recursing forever.
                var callback=next;next=null;
                if (callback!=null) callback.accept(e);
            },plugin);
            runtime.registerEvent(type,this,EventPriority.MONITOR,(listener,event)->
                    monitored.put(event,((Cancellable)event).isCancelled()),plugin);
        }
        host.require(runtime.interestedInDrop(host.user) && runtime.interestedInSwap(host.user) && runtime.interestedInHeld(host.user),
                "all hotbar hooks registered");
    }
    private <E extends PlayerEvent,R> R fire(Class<E> type,Consumer<E> callback,Supplier<R> dispatch) {
        var player=Objects.requireNonNull(Bukkit.getPlayer(host.user));
        int before=seen.size();
        next=event->callback.accept(type.cast(event));
        R result;
        try { result=dispatch.get(); } finally { next=null; }
        // Dispatch isolates exceptions, so assert callback observations back on the driver side.
        host.require(seen.size()==before+1,"one dispatch for "+type.getSimpleName());
        var visit=seen.get(before);
        host.require(type.isInstance(visit.event()) && visit.event().getPlayer()==player && !visit.cancelled() &&
                !visit.event().isAsynchronous(),"live player and uncancelled synchronous "+type.getSimpleName());
        host.require(ORIGINAL.equals(visit.live()) && ORIGINAL.equals(held()) && visit.selected()==0 && host.selected(host.user)==0,
                "preflight leaves both live hands and the selected slot untouched");
        return result;
    }
    private static boolean unsupported(Runnable action) {
        try { action.run();return false; }
        catch (UnsupportedOperationException expected) { return true; }
    }
    private static boolean retired(Item preview) {
        return BridgeTest.rejectsSession(preview::getItemStack) && BridgeTest.rejectsSession(preview::getThrower);
    }
    private Item drop(StackData offered,boolean denied,Consumer<PlayerDropItemEvent> change) {
        var valid=new ArrayList<Item>();
        var result=fire(PlayerDropItemEvent.class,e->{
            var item=e.getItemDrop();
            var copy=item.getItemStack();
            boolean exact=offered.equals(runtime.api.encode(copy));
            copy.setAmount(19);
            var fresh=item.getItemStack();
            if (exact && fresh!=copy && offered.equals(runtime.api.encode(fresh)) && host.user.equals(item.getThrower()) &&
                    unsupported(item::getUniqueId) && unsupported(item::getLocation)) valid.add(item);
            if (change!=null) change.accept(e);
        },()->runtime.denyDrop(host.user,offered));
        host.require(result==denied,"drop decision for "+offered);
        host.require(valid.size()==1,"drop preview exposes independent stacks and thrower without an invented entity");
        host.require(retired(valid.get(0)),"drop preview expires at the end of dispatch");
        return valid.get(0);
    }
    private HandSwap swap(HandSwap proposal,HandSwap expected,Consumer<PlayerSwapHandItemsEvent> change) {
        var targets=new ArrayList<HandSwap>();
        var result=fire(PlayerSwapHandItemsEvent.class,e->{
            targets.add(new HandSwap(runtime.api.encode(e.getMainHandItem()),runtime.api.encode(e.getOffHandItem())));
            if (change!=null) change.accept(e);
        },()->runtime.swapHands(host.user,proposal));
        host.require(targets.equals(List.of(proposal)),"event receives both proposed destinations in order");
        host.require(Objects.equals(result,expected),"expected hand swap "+expected+", got "+result);
        return result;
    }
    private void select(int slot,boolean denied,Consumer<PlayerItemHeldEvent> change) {
        int before=seen.size();
        var result=fire(PlayerItemHeldEvent.class,e->{if (change!=null) change.accept(e);},
                ()->runtime.denyHeld(host.user,0,slot));
        var event=(PlayerItemHeldEvent)seen.get(before).event();
        host.require(event.getPreviousSlot()==0 && event.getNewSlot()==slot && result==denied,
                "selection from slot zero to "+slot+" returns the final decision");
    }
    private void checkMonitors(int start,boolean live) {
        for (var visit:seen.subList(start,seen.size())) {
            var event=visit.event();
            if (live) host.require(Objects.equals(monitored.get(event),((Cancellable)event).isCancelled()),
                    "hotbar MONITOR missed the final cancellation state for "+event.getEventName());
            else host.require(!monitored.containsKey(event),
                    "hotbar MONITOR received a retired "+event.getEventName());
        }
    }
    private void allowed() {
        int before=seen.size();
        drop(ONE,false,null);
        swap(SWAP,SWAP,null);
        select(8,false,null);
        checkMonitors(before,true);
    }
    private void noListeners() {
        int before=seen.size();
        host.require(!runtime.interestedInDrop(host.user) && !runtime.interestedInSwap(host.user) && !runtime.interestedInHeld(host.user),
                "unused hotbar hooks are inactive");
        host.require(!runtime.denyDrop(host.user,ONE) && SWAP.equals(runtime.swapHands(host.user,SWAP)) &&
                !runtime.denyHeld(host.user,0,8) && seen.size()==before && ORIGINAL.equals(held()) &&
                host.selected(host.user)==0,"unobserved actions pass through unchanged");
    }
    private void decisions() {
        int before=seen.size();
        host.require(!runtime.denyHeld(host.user,0,0) && seen.size()==before,"reselecting the same slot emits no event");
        select(8,false,null);
        select(1,true,e->e.setCancelled(true));
        var old=drop(ONE,true,e->e.setCancelled(true));
        var stale=new ArrayList<Boolean>();
        drop(HELD,false,e->stale.add(e.getItemDrop()!=old && retired(old)));
        host.require(stale.equals(List.of(true)),"a new drop cannot revive the preceding preview");
        swap(SWAP,null,e->{e.setMainHandItem(null);e.setCancelled(true);});
        checkMonitors(before,true);
        var late=new Listener(){};
        var restored=new ArrayList<String>();
        try {
            for (var type:ACTIONS)
                runtime.registerEvent(type,late,EventPriority.HIGH,(listener,event)->{
                    var decision=(Cancellable)event;
                    if (decision.isCancelled()) restored.add(event.getEventName());
                    decision.setCancelled(false);
                },plugin);
            drop(ONE,false,e->e.setCancelled(true));
            swap(SWAP,SWAP,e->e.setCancelled(true));
            select(6,false,e->e.setCancelled(true));
            host.require(restored.equals(ACTIONS.stream().map(Class::getSimpleName).toList()),
                    "a later listener can undo each hotbar cancellation");
        } finally { HandlerList.unregisterAll(late); }
    }
    private void edits() {
        for (var empty:List.of(new HandSwap(StackData.EMPTY,HELD),new HandSwap(OTHER,StackData.EMPTY),
                new HandSwap(StackData.EMPTY,StackData.EMPTY))) swap(empty,empty,null);
        swap(SWAP,new HandSwap(StackData.EMPTY,HELD),e->e.setMainHandItem(null));
        swap(SWAP,new HandSwap(OTHER,StackData.EMPTY),e->e.setOffHandItem(null));
        swap(SWAP,new HandSwap(OTHER,StackData.EMPTY),e->e.setOffHandItem(new ItemStack(Material.AIR)));
        swap(SWAP,new HandSwap(StackData.EMPTY,StackData.EMPTY),e->{
            e.setMainHandItem(null);
            e.setOffHandItem(new ItemStack(Material.AIR));
        });
        var rewritten=new HandSwap(new StackData(OTHER.key(),2,OTHER.tag()),new StackData("minecraft:apple",4,""));
        var replacement=new ItemStack(Material.APPLE,4);
        var result=swap(SWAP,rewritten,e->{
            var main=e.getMainHandItem().clone();
            main.setAmount(2);
            e.setMainHandItem(main);
            e.setOffHandItem(replacement);
        });
        replacement.setAmount(1);
        host.require(rewritten.equals(result) && ORIGINAL.equals(held()),"returned edits are detached from listener stacks");
        var oversized=new ItemStack(Material.DIAMOND,65);
        var negative=new ItemStack(Material.APPLE,-1);
        swap(SWAP,null,e->e.setMainHandItem(oversized));
        swap(SWAP,null,e->e.setOffHandItem(negative));
        allowed();
    }
    private void unregistered() {
        var later=new Listener(){};
        var calls=new ArrayList<String>();
        try {
            for (var type:ACTIONS) {
                runtime.registerEvent(type,later,EventPriority.HIGH,(listener,event)->{
                    calls.add(event.getEventName());
                    ((Cancellable)event).setCancelled(true);
                },plugin);
                if (type==PlayerDropItemEvent.class) drop(ONE,false,e->HandlerList.unregisterAll(later));
                else if (type==PlayerSwapHandItemsEvent.class) swap(SWAP,SWAP,e->HandlerList.unregisterAll(later));
                else select(3,false,e->HandlerList.unregisterAll(later));
            }
            host.require(calls.isEmpty(),"unregistered listeners cannot veto an in-flight hand action");
        } finally { HandlerList.unregisterAll(later); }
    }
    private void failure(Class<? extends PlayerEvent> type) {
        var injected=new IllegalStateException("expected hotbar listener failure");
        var logged=new ArrayList<String>();
        var previous=PluginAccess.LOG.getFilter();
        PluginAccess.LOG.setFilter(record->{
            if (record.getThrown()==null || PluginAccess.root(record.getThrown())!=injected)
                return previous==null || previous.isLoggable(record);
            logged.add(record.getMessage());
            return false;
        });
        try {
            if (type==PlayerDropItemEvent.class) drop(ONE,true,e->{throw injected;});
            else if (type==PlayerSwapHandItemsEvent.class) swap(SWAP,null,e->{e.setOffHandItem(null);throw injected;});
            else select(2,true,e->{throw injected;});
        } finally { PluginAccess.LOG.setFilter(previous); }
        var name=type.getSimpleName();
        host.require(logged.size()==1 && logged.get(0).contains(plugin.getName()+" "+name),"hotbar failure attributed to listener");
        allowed();
    }
    private void reentry() {
        var nested=new ArrayList<Boolean>();
        Runnable attempt=()->{
            nested.add(runtime.interestedInDrop(host.user) && runtime.denyDrop(host.user,ONE));
            nested.add(runtime.interestedInSwap(host.user) && runtime.swapHands(host.user,SWAP)==null);
            nested.add(runtime.interestedInHeld(host.user) && runtime.denyHeld(host.user,0,7));
        };
        swap(SWAP,SWAP,e->attempt.run());
        select(8,false,e->attempt.run());
        drop(ONE,false,e->{
            HandlerList.unregisterAll(this);
            var other=new UUID(0,87);
            host.require(!runtime.interestedInDrop(other) && !runtime.interestedInSwap(other) &&
                    !runtime.interestedInHeld(other),"another player's hand stays off the guarded path");
            attempt.run();
        });
        host.require(nested.equals(Collections.nCopies(9,true)),"all nested hotbar actions denied even after removing the last hook");
        noListeners();
        register();
        allowed();
    }
    private void heldOnly() {
        PlayerDropItemEvent.getHandlerList().unregister(this);
        PlayerSwapHandItemsEvent.getHandlerList().unregister(this);
        host.require(runtime.interestedInHeld(host.user) && !runtime.interestedInDrop(host.user) && !runtime.interestedInSwap(host.user),
                "slot changes have an independent listener fast path");
        select(8,false,null);
        HandlerList.unregisterAll(this);
        noListeners();
        register();
    }
    private void transitions() {
        var invalidated=new ArrayList<Boolean>();
        int start=seen.size();
        drop(ONE,true,e->{
            runtime.changedWorld(host.user,"minecraft:the_nether");
            invalidated.add(retired(e.getItemDrop()));
        });
        swap(SWAP,null,e->runtime.respawn(host.user));
        select(5,true,e->runtime.changedWorld(host.user,"minecraft:the_nether"));
        select(4,true,e->runtime.respawn(host.user));
        checkMonitors(start,false);
        allowed();
        start=seen.size();
        drop(ONE,true,e->{
            runtime.quit(host.user);
            var replacement=Bukkit.getPlayer(host.user);
            invalidated.add(replacement!=null && replacement!=e.getPlayer() && retired(e.getItemDrop()));
        });
        swap(SWAP,null,e->{
            runtime.quit(host.user);
            var replacement=Bukkit.getPlayer(host.user);
            invalidated.add(replacement!=null && replacement!=e.getPlayer());
        });
        select(8,true,e->{
            runtime.quit(host.user);
            var replacement=Bukkit.getPlayer(host.user);
            invalidated.add(replacement!=null && replacement!=e.getPlayer());
        });
        host.require(invalidated.equals(Collections.nCopies(4,true)),"world changes and replacement logins invalidate pending decisions");
        select(7,true,e->runtime.quit(host.user));
        int before=seen.size();
        host.require(runtime.api.current(host.user)==null && runtime.denyHeld(host.user,0,1) &&
                seen.size()==before && runtime.api.current(host.user)==null,"late slot change cannot recreate a retired session");
        checkMonitors(start,false);
        allowed();
    }
    private void exercise() {
        var saved=held();
        try {
            host.items(host.user,Map.of(0,HELD,40,OTHER));
            noListeners();
            register();
            decisions();
            edits();
            unregistered();
            for (var type:ACTIONS) failure(type);
            reentry();
            heldOnly();
            transitions();
            runtime.disablePlugin(plugin);
            try { noListeners(); }
            finally { runtime.enablePlugin(plugin); }
            host.require(plugin.isEnabled(),"fixture plugin enabled again");
            noListeners();
            diagnostics();
        } finally {
            HandlerList.unregisterAll(this);
            host.items(host.user,Map.of(0,saved.main(),40,saved.off()));
        }
    }
    private void diagnostics() {
        var rows=runtime.diagnostics(new String[]{"events"});
        var json=runtime.diagnostics(new String[]{"events","json"});
        host.require(rows.size()==22 && json.size()==22,"fixed bridge event counters");
        for (var type:ACTIONS) {
            var name=type.getSimpleName();
            var visits=seen.stream().map(Seen::event).filter(e->e.getEventName().equals(name)).toList();
            long vetoes=visits.stream().filter(e->((Cancellable)e).isCancelled()).count();
            String summary="event="+name+" registered=0 dispatched="+visits.size()+
                    " cancelled="+vetoes+" failed=1";
            host.require(rows.stream().filter(s->s.startsWith(summary+" lastTick=")).count()==1,
                    "count each bridge dispatch and final veto once for "+name);
            host.require(json.stream().filter(s->s.contains("\"event\":\""+name+"\",\"registered\":0,\"dispatched\":"+
                    visits.size()+",\"cancelled\":"+vetoes+",\"failed\":1,")).count()==1,"machine readable "+name);
        }
        runtime.callEvent(new PlayerSwapHandItemsEvent(Bukkit.getPlayer(host.user),null,null));
        runtime.callEvent(new PlayerItemHeldEvent(Bukkit.getPlayer(host.user),0,8));
        host.require(runtime.diagnostics(new String[]{"events"}).equals(rows),"plugin-originated events are excluded");
        host.require(runtime.diagnostics(new String[]{"events","clear"}).get(0).startsWith("Usage:") &&
                runtime.diagnostics(new String[]{"events","json","extra"}).get(0).startsWith("Usage:") &&
                runtime.diagnostics(new String[]{"events","json"}).equals(json),"diagnostics are read-only");
        var visitor=new dev.soil.contract.Bridge.Sender(host.user,s->{},false);
        var console=new dev.soil.contract.Bridge.Sender(null,s->{},true);
        host.require(!runtime.command(visitor,"soilplugins",new String[]{"events","json"}) &&
                runtime.complete(visitor,"soilplugins",new String[]{"ev"}).isEmpty(),"no diagnostics without permission");
        host.require(runtime.complete(console,"soilplugins",new String[]{"ev"}).equals(List.of("events")) &&
                runtime.complete(console,"soilplugins",new String[]{"events","j"}).equals(List.of("json")),
                "operator event completions");
    }
}

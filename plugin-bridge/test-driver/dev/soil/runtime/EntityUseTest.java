package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Rotation;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

/** Each entity action has an independent handler list, including the Paper frame event. */
final class EntityUseTest implements Listener {
    private final BridgeTest host;
    private final PluginRuntime runtime;
    private final Plugin plugin;
    private final Listener later=new Listener(){};
    private Consumer<Event> next;
    private Throwable failure;
    private BooleanSupplier inaccessible;
    private int calls;

    static void run(BridgeTest host,PluginRuntime runtime) {
        new EntityUseTest(host,runtime).exercise();
    }
    private EntityUseTest(BridgeTest host,PluginRuntime runtime) {
        this.host=host;
        this.runtime=runtime;
        plugin=Objects.requireNonNull(runtime.getPlugin("SoilWelcome"));
    }
    @EventHandler public void ordinary(PlayerInteractEntityEvent event) { observe(PlayerInteractEntityEvent.class,event); }
    private void observe(Class<? extends Event> type,Event event) {
        calls++;
        var check=next;
        next=null; // Count unexpected recursion without invoking the same action again.
        if (check==null) return;
        try {
            host.require(event.getClass()==type,"entity use delivered to its own handler list");
            check.accept(event);
        } catch (Throwable t) { failure=t; }
    }
    private void inspect(EntityUse input,PlayerInteractEntityEvent event) {
        var target=event.getRightClicked();
        var info=input.target();
        host.require(!event.isAsynchronous() && !event.isCancelled() && event.getPlayer()==Bukkit.getPlayer(host.user) &&
                event.getHand()==(input.offHand() ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND) &&
                (event instanceof PlayerInteractAtEntityEvent)==(input.hit()!=null),"entity interaction kind, player and hand");
        if (event instanceof PlayerInteractAtEntityEvent at) {
            var hit=input.hit();
            at.getClickedPosition().setX(99);
            host.require(at.getClickedPosition().equals(new Vector(hit.x(),hit.y(),hit.z())),"detached local hit vector");
        }
        host.require(info.id().equals(target.getUniqueId()) && info.numericId()==target.getEntityId() &&
                info.key().equals(target.getType().getKey().toString()) &&
                info.position().equals(runtime.api.position(target.getLocation())),"entity identity and world position");
        Supplier<ItemStack> item;
        Runnable write;
        if (target instanceof ArmorStand stand) {
            var equipment=stand.getEquipment();
            item=equipment::getHelmet;
            write=()->equipment.setHelmet(null);
        } else {
            var frame=(ItemFrame)target;
            var rotation=input.rotation()==1 ? Rotation.CLOCKWISE_45 : Rotation.COUNTER_CLOCKWISE_45;
            host.require((target instanceof GlowItemFrame)==info.key().equals("minecraft:glow_item_frame") &&
                    frame.getRotation()==rotation && frame.getFacing().name().equals(input.facing()),
                    "frame kind, rotation and facing");
            item=frame::getItem;
            write=()->frame.setItem(null);
        }
        item.get().setAmount(2);
        try { write.run();throw new AssertionError("writable entity snapshot"); }
        catch (UnsupportedOperationException expected) { /* read-only */ }
        host.require(input.items().get(input.items().size()-1).equals(runtime.api.encode(item.get())),"detached entity item");
        inaccessible=()->BridgeTest.rejectsSession(target::getLocation) && BridgeTest.rejectsSession(item::get);
        host.require(CompletableFuture.supplyAsync(inaccessible::getAsBoolean).orTimeout(3,TimeUnit.SECONDS).join(),
                "entity reads require the owner");
    }
    private void fire(EntityUse input,boolean allowed,Consumer<PlayerInteractEntityEvent> action) {
        int before=calls;
        host.require(runtime.interestedInEntityUse(host.user,input.hit()!=null),"registered entity action reaches the bridge");
        inaccessible=null;
        next=raw->{ var e=(PlayerInteractEntityEvent)raw;inspect(input,e);action.accept(e); };
        boolean result;
        try { result=runtime.entityUse(input); } finally { next=null; }
        if (failure!=null) throw new AssertionError("entity callback for "+input.target().key(),failure);
        host.require(inaccessible!=null && calls==before+1 && result==allowed,"single entity decision for "+input.target().key());
        host.require(inaccessible.getAsBoolean(),"entity and equipment expire after dispatch");
    }
    private void bypass(EntityUse input) {
        int before=calls;
        host.require(!runtime.interestedInEntityUse(host.user,input.hit()!=null) && runtime.entityUse(input) && before==calls,
                "unobserved entity action passes through");
    }
    private void listenerFailure(EntityUse input) {
        var injected=new IllegalStateException("expected entity listener failure");
        var logged=new ArrayList<String>();
        var previous=PluginAccess.LOG.getFilter();
        PluginAccess.LOG.setFilter(record->{
            if (record.getThrown()==null || PluginAccess.root(record.getThrown())!=injected)
                return previous==null || previous.isLoggable(record);
            logged.add(record.getMessage());
            return false;
        });
        try {
            runtime.registerEvent(PlayerInteractEntityEvent.class,later,EventPriority.HIGH,(l,e)->{ throw injected; },plugin);
            fire(input,false,e->{});
        } finally {
            HandlerList.unregisterAll(later);
            PluginAccess.LOG.setFilter(previous);
        }
        host.require(logged.size()==1 && logged.get(0).contains(plugin.getName()+" PlayerInteractEntityEvent"),
                "entity listener failure recorded once");
        fire(input,true,e->{});
    }
    private void transitions(EntityUse frame,EntityUse stand) {
        var monitored=new ArrayList<PlayerInteractEntityEvent>();
        try {
            for (var type:List.of(PlayerInteractEntityEvent.class,PlayerInteractAtEntityEvent.class))
                runtime.registerEvent(type,later,EventPriority.MONITOR,(l,e)->monitored.add((PlayerInteractEntityEvent)e),plugin);
            fire(frame,false,e->e.setCancelled(true));
            host.require(monitored.size()==1 && monitored.get(0).isCancelled(),"ordinary cancellation reaches MONITOR");
            fire(frame,false,e->{
                runtime.changedWorld(host.user,"minecraft:the_nether");
                host.require(inaccessible.getAsBoolean(),"world change retires the frame immediately");
            });
            fire(stand,false,e->{
                runtime.respawn(host.user);
                host.require(inaccessible.getAsBoolean(),"respawn retires the stand and equipment immediately");
            });
            host.require(monitored.size()==1,"later listeners never receive retired targets");
            var player=Bukkit.getPlayer(host.user);
            var manual=new PlayerInteractEntityEvent(player,player,EquipmentSlot.HAND);
            runtime.callEvent(manual);
            fire(stand,true,e->{});
            host.require(monitored.size()==3 && monitored.get(1)==manual && monitored.get(2) instanceof PlayerInteractAtEntityEvent,
                    "plugin events and subsequent native actions still reach MONITOR");
        } finally { HandlerList.unregisterAll(later); }
    }
    private static EntityUse withItem(EntityUse input,int slot,StackData item) {
        var items=new ArrayList<>(input.items());
        items.set(slot,item);
        return new EntityUse(input.player(),input.target(),input.offHand(),input.hit(),items,input.rotation(),input.facing());
    }
    private void swap(EntityUse stand,int index,EquipmentSlot slot,StackData held) {
        int before=calls;
        inaccessible=null;
        next=raw->{
            var event=(PlayerArmorStandManipulateEvent)raw;
            var target=event.getRightClicked();
            var equipment=target.getEquipment();
            var worn=stand.items().get(index);
            var playerItem=event.getPlayerItem();
            var standItem=event.getArmorStandItem();
            var equipped=equipment.getItem(slot);
            host.require(event.getSlot()==slot && event.getHand()==EquipmentSlot.OFF_HAND &&
                    event.getPlayer()==Bukkit.getPlayer(host.user) && !event.isCancelled(),"stand hand and slot are distinct");
            host.require(playerItem!=null && standItem!=null && equipped!=null &&
                    runtime.api.encode(playerItem).equals(held) && runtime.api.encode(standItem).equals(worn) &&
                    runtime.api.encode(equipped).equals(worn),"stand item snapshots match "+slot);
            playerItem.setAmount(2);
            standItem.setAmount(3);
            equipped.setAmount(4);
            host.require(playerItem.getAmount()==2 && standItem.getAmount()==3 &&
                    runtime.api.encode(equipment.getItem(slot)).equals(worn),"independent stand and hand copies at "+slot);
            host.require(!runtime.entityUse(stand) && !runtime.manipulateStand(stand,index,held),
                    "stand callback blocks both kinds of same-player reentry");
            inaccessible=()->BridgeTest.rejectsSession(target::getLocation) &&
                    BridgeTest.rejectsSession(()->equipment.getItem(slot));
            if (slot==EquipmentSlot.HEAD) event.setCancelled(true);
        };
        boolean allowed;
        try { allowed=runtime.manipulateStand(stand,index,held); } finally { next=null; }
        if (failure!=null) throw new AssertionError("stand callback for "+slot,failure);
        host.require(calls==before+1 && allowed==(slot!=EquipmentSlot.HEAD),"single stand decision at "+slot);
        host.require(inaccessible!=null && inaccessible.getAsBoolean(),"expired stand swap target and equipment");
    }
    private void manipulation(EntityUse stand) {
        var slots=List.of(EquipmentSlot.HAND,EquipmentSlot.OFF_HAND,EquipmentSlot.FEET,
                EquipmentSlot.LEGS,EquipmentSlot.CHEST,EquipmentSlot.HEAD);
        var held=new StackData("minecraft:iron_helmet",1,"{soil:87s}");
        var opaque=new StackData("minecraft:iron_helmet",1,"",true);
        host.require(!runtime.interestedInStandManipulation(host.user) && runtime.manipulateStand(stand,5,held),
                "no stand listeners, no bridge decision");
        try {
            runtime.registerEvent(PlayerArmorStandManipulateEvent.class,later,EventPriority.NORMAL,
                    (l,e)->observe(PlayerArmorStandManipulateEvent.class,(PlayerArmorStandManipulateEvent)e),plugin);
            host.require(runtime.interestedInStandManipulation(host.user) && !runtime.interestedInEntityUse(host.user,true) &&
                    !runtime.interestedInEntityUse(host.user,false) && !runtime.interestedInFrameChange(host.user),
                    "stand listener independently reaches the native swap");
            var rows=runtime.diagnostics(new String[]{"events"});
            int before=calls;
            var target=PluginAccess.proxy(ArmorStand.class,"ManualStand",(p,m,a)->{ throw new AssertionError(m); });
            var manual=new PlayerArmorStandManipulateEvent(Bukkit.getPlayer(host.user),target,runtime.api.stack(held),
                    runtime.api.stack(stand.items().get(5)),EquipmentSlot.HEAD,EquipmentSlot.HAND);
            next=e->{ if (e==manual) manual.setCancelled(true); };
            try { runtime.callEvent(manual); } finally { next=null; }
            host.require(calls==before+1 && manual.isCancelled() && runtime.diagnostics(new String[]{"events"}).equals(rows),
                    "plugin stand manipulation reaches its listener without changing bridge counters");
            before=calls;
            host.require(runtime.manipulateStand(stand,5,opaque) && calls==before,"native hand passes without a stand event");
            host.require(runtime.manipulateStand(withItem(stand,5,opaque),5,held) && calls==before,
                    "native target slot passes without a stand event");
            var unknown=new StackData("othermod:hat",1,"{soil:88s}");
            host.require(runtime.manipulateStand(stand,5,unknown) &&
                    runtime.manipulateStand(withItem(stand,5,unknown),5,held) && calls==before,
                    "unmapped items on either side stay native");
            host.require(runtime.diagnostics(new String[]{"events"}).equals(rows),"native-only swaps have no bridge dispatch");
            for (int i=0;i<slots.size();i++) swap(stand,i,slots.get(i),i==0 ? StackData.EMPTY : held);
            swap(withItem(stand,1,StackData.EMPTY),1,EquipmentSlot.OFF_HAND,held);
            swap(withItem(stand,5,opaque),0,EquipmentSlot.HAND,held);
        } finally { HandlerList.unregisterAll(later); }
        host.require(!runtime.interestedInStandManipulation(host.user),"stand handler removed");
    }
    private void change(EntityUse input,StackData proposed,boolean allowed,Consumer<PlayerItemFrameChangeEvent> action) {
        var current=input.items().get(0);
        boolean place=current.amount()==0;
        int before=calls;
        inaccessible=null;
        next=raw->{
            var event=(PlayerItemFrameChangeEvent)raw;
            var frame=event.getItemFrame();
            host.require(!event.isAsynchronous() && !event.isCancelled() && event.getPlayer()==Bukkit.getPlayer(host.user) &&
                    event.getAction()==(place ? ItemFrameChangeAction.PLACE : ItemFrameChangeAction.ROTATE) &&
                    frame.getUniqueId().equals(input.target().id()) && frame.getRotation()==Rotation.values()[input.rotation()] &&
                    (frame instanceof GlowItemFrame)==input.target().key().equals("minecraft:glow_item_frame"),
                    "frame change exposes the original target and action");
            var old=frame.getItem();
            host.require(current.equals(runtime.api.encode(old)) && old!=event.getItemStack(),"old frame and proposal are separate");
            old.setAmount(3);
            host.require(current.equals(runtime.api.encode(frame.getItem())) && proposed.equals(runtime.api.encode(event.getItemStack())),
                    "editing a frame read cannot change the target or proposal");
            inaccessible=()->BridgeTest.rejectsSession(frame::getItem) && BridgeTest.rejectsSession(frame::getRotation);
            action.accept(event);
        };
        boolean result;
        try { result=runtime.changeFrame(input,proposed,place); } finally { next=null; }
        if (failure!=null) throw new AssertionError("frame change for "+input.target().key(),failure);
        host.require(calls==before+1 && result==allowed,"one frame change decision for "+input.target().key());
        host.require(inaccessible!=null && inaccessible.getAsBoolean(),"frame change view expires after dispatch");
    }
    private void frameChanges(EntityUse frame,EntityUse glow,EntityUse stand) {
        var empty=withItem(frame,0,StackData.EMPTY);
        var emptyGlow=withItem(glow,0,StackData.EMPTY);
        var held=new StackData("minecraft:emerald",1,"{soil:89s}");
        var shown=frame.items().get(0);
        var previous=runtime.diagnostics(new String[]{"events"});
        host.require(!runtime.interestedInFrameChange(host.user) && runtime.changeFrame(empty,held,true) &&
                runtime.changeFrame(glow,shown,false) && previous.equals(runtime.diagnostics(new String[]{"events"})),
                "unobserved frame changes pass through without dispatch");
        try {
            runtime.registerEvent(PlayerItemFrameChangeEvent.class,later,EventPriority.NORMAL,
                    (l,e)->observe(PlayerItemFrameChangeEvent.class,e),plugin);
            host.require(runtime.interestedInFrameChange(host.user) && !runtime.interestedInEntityUse(host.user,false) &&
                    !runtime.interestedInEntityUse(host.user,true) && !runtime.interestedInStandManipulation(host.user),
                    "a frame listener alone reaches the native action");
            var rows=runtime.diagnostics(new String[]{"events"});
            int before=calls;
            for (var opaque:List.of(new StackData(held.key(),1,"",true),new StackData("othermod:gem",1,""))) {
                host.require(runtime.changeFrame(empty,opaque,true) && runtime.changeFrame(withItem(glow,0,opaque),opaque,false),
                        "unmapped frame items stay native");
            }
            host.require(calls==before && rows.equals(runtime.diagnostics(new String[]{"events"})),
                    "unmapped frame items are never dispatched as air");
            change(empty,held,true,e->{});
            change(glow,shown,true,e->e.setItemStack(e.getItemStack().clone()));
            change(emptyGlow,held,false,e->e.setCancelled(true));
            change(frame,shown,false,e->e.setCancelled(true));
            var edited=new StackData(shown.key(),1,held.tag());
            change(empty,held,false,e->e.setItemStack(runtime.api.stack(edited))); // Type only.
            change(frame,shown,false,e->e.setItemStack(runtime.api.stack(edited))); // Tag only.
            change(emptyGlow,held,false,e->e.getItemStack().setAmount(2));
            change(glow,shown,false,e->e.setItemStack(null));
            change(frame,shown,false,e->{
                runtime.respawn(host.user);
                host.require(inaccessible.getAsBoolean(),"respawn retires the frame change immediately");
            });
            runtime.registerEvent(PlayerItemFrameChangeEvent.class,later,EventPriority.HIGH,(l,e)->calls++,plugin);
            change(emptyGlow,held,true,e->{
                HandlerList.unregisterAll(later);
                host.require(runtime.interestedInFrameChange(host.user) && !runtime.interestedInFrameChange(new UUID(0,84)) &&
                        !runtime.changeFrame(frame,shown,false) && !runtime.entityUse(frame) &&
                        !runtime.manipulateStand(stand,5,held),"removing the final frame listener cannot bypass same-player guards");
            });
        } finally { HandlerList.unregisterAll(later); }
        var rows=runtime.diagnostics(new String[]{"events"});
        host.require(!runtime.interestedInFrameChange(host.user) && rows.size()==22 && previous.subList(0,21).equals(rows.subList(0,21)),
                "frame changes leave the preceding twenty-one event rows unchanged");
        var json=runtime.diagnostics(new String[]{"events","json"});
        host.require(rows.get(21).startsWith("event=PlayerItemFrameChangeEvent registered=0 dispatched=10 cancelled=2 failed=0 ") &&
                json.size()==22 && json.get(21).contains("\"event\":\"PlayerItemFrameChangeEvent\",\"registered\":0,\"dispatched\":10,\"cancelled\":2,\"failed\":0,"),
                "frame decisions have their own counter");
    }
    private void exercise() {
        var pos=new Position("minecraft:overworld",-4.25,71.5,8.875,90,0);
        var diamond=new StackData("minecraft:diamond",1,"{soil:81s}");
        var frame=new EntityUse(host.user,new EntityInfo(new UUID(0,81),"minecraft:item_frame",181,pos,null,0,0,0),
                false,null,List.of(diamond),1,"NORTH");
        var glow=new EntityUse(host.user,new EntityInfo(new UUID(0,82),"minecraft:glow_item_frame",182,pos,null,0,0,0),
                true,null,List.of(diamond),7,"EAST");
        var stand=new EntityUse(host.user,new EntityInfo(new UUID(0,83),"minecraft:armor_stand",183,pos,null,0,0,0),
                true,new Hit(-0.125,1.625,0.25),List.of(diamond,new StackData("minecraft:emerald",1,"{soil:82s}"),
                new StackData("minecraft:iron_boots",1,"{soil:83s}"),new StackData("minecraft:iron_leggings",1,"{soil:84s}"),
                new StackData("minecraft:iron_chestplate",1,"{soil:85s}"),new StackData("minecraft:iron_helmet",1,"{soil:86s}")),0,"NORTH");
        try {
            runtime.registerEvents(this,plugin);
            bypass(stand);
            fire(frame,false,e->e.setCancelled(true));
            HandlerList.unregisterAll(this);
            runtime.registerEvent(PlayerInteractAtEntityEvent.class,this,EventPriority.NORMAL,
                    (l,e)->observe(PlayerInteractAtEntityEvent.class,(PlayerInteractAtEntityEvent)e),plugin);
            bypass(frame);
            fire(stand,false,e->e.setCancelled(true));
            runtime.registerEvents(this,plugin);
            fire(glow,true,e->{});
            fire(new EntityUse(host.user,stand.target(),false,null,stand.items(),0,"NORTH"),true,e->{});
            fire(new EntityUse(host.user,frame.target(),true,new Hit(0,0.125,0),frame.items(),1,"NORTH"),true,e->{});
            runtime.registerEvent(PlayerInteractAtEntityEvent.class,later,EventPriority.HIGH,(l,e)->calls++,plugin,true);
            runtime.registerEvent(PlayerInteractAtEntityEvent.class,later,EventPriority.HIGHEST,
                    (l,e)->((Cancellable)e).setCancelled(false),plugin);
            fire(stand,true,e->e.setCancelled(true));
            HandlerList.unregisterAll(later);
            listenerFailure(frame);
            transitions(frame,stand);
            runtime.registerEvent(PlayerInteractAtEntityEvent.class,this,EventPriority.HIGH,(l,e)->calls++,plugin);
            fire(stand,true,e->{
                HandlerList.unregisterAll(this);
                var other=new UUID(0,84);
                host.require(!runtime.interestedInEntityUse(other,true) && !runtime.interestedInEntityUse(other,false) &&
                        !runtime.interestedInStandManipulation(other) && runtime.interestedInStandManipulation(host.user),
                        "pending entity work belongs to one player");
                host.require(runtime.interestedInEntityUse(host.user,true) && runtime.interestedInEntityUse(host.user,false) &&
                        runtime.interestedInFrameChange(host.user) && !runtime.changeFrame(frame,diamond,false) &&
                        !runtime.entityUse(stand) && !runtime.entityUse(frame),"unregistering cannot bypass same-player reentry");
            });
        } finally {
            HandlerList.unregisterAll(later);
            HandlerList.unregisterAll(this);
        }
        bypass(frame);
        bypass(stand);
        var previous=runtime.diagnostics(new String[]{"events"});
        manipulation(stand);
        var rows=runtime.diagnostics(new String[]{"events"});
        host.require(previous.size()==22 && rows.size()==22 && previous.subList(0,20).equals(rows.subList(0,20)) &&
                previous.get(21).equals(rows.get(21)),"stand manipulations leave other event rows unchanged");
        host.require(rows.get(20).startsWith("event=PlayerArmorStandManipulateEvent registered=0 dispatched=8 cancelled=1 failed=0 "),
                "stand decisions have their own counter");
        host.require(rows.stream().anyMatch(r->r.startsWith("event=PlayerInteractEntityEvent registered=0 dispatched=7 cancelled=2 failed=1 ")) &&
                rows.stream().anyMatch(r->r.startsWith("event=PlayerInteractAtEntityEvent registered=0 dispatched=6 cancelled=1 failed=0 ")),
                "ordinary and precise entity actions have separate counts");
        frameChanges(frame,glow,stand);
    }
}

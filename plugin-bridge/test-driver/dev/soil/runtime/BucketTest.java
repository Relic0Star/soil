package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/** Exercise the Bukkit decision in InteractionTest's live session, without simulating fluid writes. */
final class BucketTest implements Listener {
    private final InteractionTest.ClickHost host;
    private final PluginRuntime runtime;
    private final Plugin plugin;
    private Predicate<PlayerBucketEvent> next;
    private int calls;
    private boolean observed;

    static void run(InteractionTest.ClickHost host,PluginRuntime runtime) {
        new BucketTest(host,runtime).exercise();
    }
    private BucketTest(InteractionTest.ClickHost host,PluginRuntime runtime) {
        this.host=host;
        this.runtime=runtime;
        plugin=Objects.requireNonNull(runtime.getPlugin("SoilWelcome"));
    }
    private void watch(boolean fill) {
        runtime.registerEvent(fill ? PlayerBucketFillEvent.class : PlayerBucketEmptyEvent.class,
                this,EventPriority.NORMAL,(listener,event)->{
                    calls++;
                    // An unexpected recursive dispatch must fail the count without recursing again.
                    var check=next;
                    next=null;
                    if (check!=null) observed=check.test((PlayerBucketEvent)event);
                },plugin);
    }
    private void fire(BucketUse input,String label,boolean allowed,Predicate<PlayerBucketEvent> action) {
        int before=calls;
        observed=false;
        next=e->!e.isAsynchronous() && !e.isCancelled() && e.getPlayer()==Bukkit.getPlayer(host.user) &&
                (input.fill() ? e instanceof PlayerBucketFillEvent : e instanceof PlayerBucketEmptyEvent) &&
                e.getBlock().equals(runtime.api.block(input.affected())) &&
                e.getBlockClicked().equals(runtime.api.block(input.clicked())) && e.getBlockFace().name().equals(input.face()) &&
                e.getHand()==(input.offHand() ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND) &&
                e.getBucket().getKey().toString().equals(input.bucket().key()) &&
                input.result().equals(runtime.api.encode(e.getItemStack())) && action.test(e);
        boolean result;
        try { result=runtime.bucket(input); } finally { next=null; }
        // The event manager isolates callback failures. Check completion outside the listener.
        String name=(input.fill() ? "fill " : "empty ")+label;
        host.require(calls==before+1 && observed,"exactly one matching bucket event for "+name);
        host.require(result==allowed,"bucket decision for "+name);
    }
    private void idle(BucketUse fill,BucketUse empty) {
        int before=calls;
        host.require(!runtime.interestedInBucket(host.user,true) && !runtime.interestedInBucket(host.user,false) &&
                runtime.bucket(fill) && runtime.bucket(empty) && calls==before,"unobserved bucket actions pass through");
    }
    private BucketUse forOtherPlayer(BucketUse input) {
        return new BucketUse(host.other,input.affected(),input.clicked(),input.face(),input.offHand(),
                input.bucket(),input.result(),input.fill());
    }
    private void transitions(BucketUse input) {
        var monitored=new ArrayList<PlayerBucketEvent>();
        try {
            watch(input.fill());
            runtime.registerEvent(input.fill() ? PlayerBucketFillEvent.class : PlayerBucketEmptyEvent.class,
                    this,EventPriority.MONITOR,(listener,event)->monitored.add((PlayerBucketEvent)event),plugin);
            for (boolean respawn:List.of(false,true)) {
                String change=respawn ? "respawn" : "world change";
                fire(input,change,false,e->{
                    if (respawn) runtime.respawn(host.user);
                    else runtime.changedWorld(host.user,"minecraft:the_nether");
                    return true;
                });
                host.require(monitored.isEmpty(),"later listener received a stale bucket event after "+change);
                var retry=new ArrayList<PlayerBucketEvent>();
                fire(input,"retry after "+change,true,retry::add);
                host.require(monitored.size()==1 && monitored.get(0)==retry.get(0),
                        "later listener must receive the fresh bucket event after "+change);
                monitored.clear();
            }
        } finally { HandlerList.unregisterAll(this); }
    }
    private void exercise() {
        var source=new Position("minecraft:overworld",-5,71,8,0,0);
        var adjacent=new Position(source.world(),-4,71,8,0,0);
        var bucket=new StackData("minecraft:bucket",1,"{soil:61s}");
        var fill=new BucketUse(host.user,source,source,"UP",false,bucket,
                new StackData("minecraft:water_bucket",1,"{soil:62s}"),true);
        var empty=new BucketUse(host.user,adjacent,source,"EAST",true,
                new StackData("minecraft:lava_bucket",1,""),bucket,false);
        var guest=Objects.requireNonNull(Bukkit.getPlayer(host.other));
        host.require(guest!=Bukkit.getPlayer(host.user) && runtime.api.current(host.other)==guest && guest.isOnline(),
                "second active bucket player");
        var guestFill=forOtherPlayer(fill);
        var guestEmpty=forOtherPlayer(empty);
        idle(fill,empty);
        for (var input:List.of(fill,empty)) {
            var other=input.fill() ? empty : fill;
            try {
                watch(input.fill());
                int before=calls;
                host.require(runtime.interestedInBucket(host.user,input.fill()) && !runtime.interestedInBucket(host.user,other.fill()) &&
                        runtime.bucket(other) && calls==before,"independent bucket subscriptions");
                fire(input,"cancel",false,e->{ e.setCancelled(true);return true; });
                fire(input,"retry",true,e->true);
                fire(input,"quantity only",false,e->{ e.getItemStack().setAmount(2);return true; });
                fire(input,"strip tag only",false,e->{
                    e.setItemStack(new ItemStack(e.getItemStack().getType()));
                    return true;
                });
                fire(input,"type only",false,e->{
                    e.setItemStack(runtime.api.stack(new StackData("minecraft:emerald",1,input.result().tag())));
                    return true;
                });
                fire(input,"equal copy",true,e->{ e.setItemStack(e.getItemStack().clone());return true; });
                for (String change:List.of("world change","cancel","replace")) {
                    var reads=new ArrayList<Boolean>();
                    fire(input,change+" during result encoding",false,e->{
                        e.setItemStack(new ItemStack(e.getItemStack()) {
                            @Override public int getAmount() {
                                if (reads.isEmpty()) {
                                    reads.add(true);
                                    switch (change) {
                                        case "world change" -> runtime.changedWorld(host.user,"minecraft:the_nether");
                                        case "cancel" -> e.setCancelled(true);
                                        case "replace" -> e.setItemStack(new ItemStack(Material.EMERALD));
                                    }
                                }
                                return super.getAmount();
                            }
                        });
                        return true;
                    });
                    host.require(reads.size()==1,"the replacement was inspected before committing the bucket result");
                    fire(input,"fresh attempt after result encoding",true,e->true);
                }
                watch(other.fill());
                fire(input,"same player reentry",true,e->!runtime.bucket(input) && !runtime.bucket(other));
                fire(other,"after reentry",true,e->true);
                runtime.registerEvent(input.fill() ? PlayerBucketFillEvent.class : PlayerBucketEmptyEvent.class,
                        this,EventPriority.HIGH,(listener,event)->calls++,plugin);
                var guestRows=new ArrayList<List<String>>();
                fire(input,"unsubscribe during dispatch",true,e->{
                    HandlerList.unregisterAll(this);
                    // Capture both snapshots before the outer event records its own completion.
                    guestRows.add(runtime.diagnostics(new String[]{"events"}));
                    boolean filled=runtime.bucket(guestFill);
                    boolean emptied=runtime.bucket(guestEmpty);
                    guestRows.add(runtime.diagnostics(new String[]{"events"}));
                    return runtime.interestedInBucket(host.user,true) && runtime.interestedInBucket(host.user,false) &&
                            runtime.interestedInChanges(host.user) && !runtime.interestedInChanges(host.other) &&
                            !runtime.interestedInBucket(host.other,true) && !runtime.interestedInBucket(host.other,false) &&
                            !runtime.bucket(input) && !runtime.bucket(other) && filled && emptied;
                });
                host.require(guestRows.size()==2 && guestRows.get(0).equals(guestRows.get(1)),
                        "unobserved actions by the second player must leave bucket diagnostics unchanged");
            } finally { HandlerList.unregisterAll(this); }
            idle(fill,empty);
            transitions(input);
            idle(fill,empty);
        }
    }
}

package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.bukkit.Material;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/** Check callback lifetimes and decisions without simulating a native transfer. */
final class HopperTest implements Listener {
    private static final StackData STACK=new StackData("minecraft:diamond",4,"{soil:51s}");
    private static final StackData ONE=new StackData(STACK.key(),1,STACK.tag());
    private final BridgeTest host;
    private final PluginRuntime runtime;
    private final Plugin plugin;
    private final Listener later=new Listener(){};
    private final List<Event> calls=new ArrayList<>();
    private Predicate<Event> next;
    private boolean observed;

    static void run(BridgeTest host,PluginRuntime runtime) {
        new HopperTest(host,runtime).exercise();
    }
    private HopperTest(BridgeTest host,PluginRuntime runtime) {
        this.host=host;
        this.runtime=runtime;
        plugin=Objects.requireNonNull(runtime.getPlugin("SoilWelcome"));
    }
    private static Storage storage(StorageType type,int x,StackData first) {
        var items=new ArrayList<>(Collections.nCopies(type==StorageType.HOPPER ? 5 : 27,StackData.EMPTY));
        items.set(0,first);
        return new Storage(new Position("minecraft:overworld",x,70,0,0,0),type,List.copyOf(items));
    }
    private void watch(Class<? extends Event> type) {
        runtime.registerEvent(type,this,EventPriority.NORMAL,(listener,event)->{
            calls.add(event);
            // Count a recursive dispatch without invoking the same callback again.
            var check=next;next=null;
            if (check!=null) observed=check.test(event);
        },plugin);
    }
    private void watchLater(Class<? extends Event> type) {
        runtime.registerEvent(type,later,EventPriority.HIGH,(listener,event)->calls.add(event),plugin);
    }
    private <E extends Event> E fire(Class<E> type,BooleanSupplier send,boolean allowed,Predicate<E> check) {
        int before=calls.size();
        observed=false;
        next=e->!e.isAsynchronous() && !((Cancellable)e).isCancelled() && check.test(type.cast(e));
        boolean result;
        try { result=send.getAsBoolean(); } finally { next=null; }
        // The event manager isolates listener exceptions. Assert on the driver side.
        host.require(calls.size()==before+1 && observed,"one live synchronous "+type.getSimpleName());
        host.require(result==allowed,"expected "+type.getSimpleName()+" allowed="+allowed);
        return type.cast(calls.get(before));
    }
    private boolean storage(Inventory inventory,Storage input) {
        return inventory.getType().name().equals(input.type().name()) && inventory.getSize()==input.items().size() &&
                input.items().get(0).equals(runtime.api.encode(inventory.getItem(0)));
    }
    private void move(HopperMove input,boolean allowed,Predicate<InventoryMoveItemEvent> action) {
        var event=fire(InventoryMoveItemEvent.class,()->runtime.hopperMove(input),allowed,e->
                e.getInitiator()==(input.push() ? e.getSource() : e.getDestination()) &&
                storage(e.getSource(),input.source()) && storage(e.getDestination(),input.destination()) &&
                input.item().equals(runtime.api.encode(e.getItem())) && action.test(e));
        host.require(BridgeTest.rejectsSession(()->event.getSource().getItem(0)) &&
                BridgeTest.rejectsSession(()->event.getDestination().getItem(0)),"both transfer views expire");
    }
    private static boolean readOnly(Runnable change) {
        try { change.run();return false; }
        catch (UnsupportedOperationException expected) { return true; }
    }
    private void doubleChest(Storage hopper) {
        var slots=new ArrayList<>(Collections.nCopies(54,StackData.EMPTY));
        slots.set(0,STACK);
        slots.set(27,new StackData("minecraft:apple",3,""));
        var side=new Position(hopper.location().world(),1,70,0.5,0,0);
        var above=new Position(hopper.location().world(),0.5,71,0,0,0);
        for (var type:StorageType.values()) if (type!=StorageType.CHEST) {
            try {
                new Storage(side,type,slots);
                throw new AssertionError(type+" accepted a double chest inventory");
            } catch (IllegalArgumentException expected) { /* Only chests have two halves. */ }
        }
        var push=new HopperMove(hopper,new Storage(side,StorageType.CHEST,slots),ONE,true);
        var pull=new HopperMove(new Storage(above,StorageType.CHEST,slots),hopper,ONE,false);
        for (var input:List.of(push,pull)) {
            move(input,false,e->{
                var chest=input.push() ? e.getDestination() : e.getSource();
                e.setCancelled(true);
                // move() checks slot 0 and both view lifetimes. The second half starts at 27.
                chest.getItem(27).setAmount(1);
                return (input.push() ? side : above).equals(runtime.api.position(chest.getLocation())) &&
                        slots.get(27).equals(runtime.api.encode(chest.getItem(27))) &&
                        readOnly(()->chest.setItem(0,null)) && readOnly(()->chest.clear(27));
            });
            move(input,true,e->true);
        }
    }
    private void pickup(HopperPickup input,boolean allowed,Predicate<InventoryPickupItemEvent> action) {
        var event=fire(InventoryPickupItemEvent.class,()->runtime.hopperPickup(input),allowed,e->{
            var item=e.getItem();
            var copy=item.getItemStack();
            copy.setAmount(1);
            return storage(e.getInventory(),input.inventory()) && input.item().id().equals(item.getUniqueId()) &&
                    input.stack().equals(runtime.api.encode(item.getItemStack())) && item.getPickupDelay()==input.delay() &&
                    Objects.equals(input.owner(),item.getOwner()) && Objects.equals(input.thrower(),item.getThrower()) &&
                    readOnly(()->item.setPickupDelay(5)) && readOnly(()->item.setItemStack(copy)) &&
                    readOnly(()->item.setOwner(input.item().id())) && readOnly(()->item.setThrower(input.item().id())) &&
                    readOnly(item::remove) && action.test(e);
        });
        var item=event.getItem();
        host.require(BridgeTest.rejectsSession(()->event.getInventory().getItem(0)) &&
                BridgeTest.rejectsSession(item::getItemStack) && BridgeTest.rejectsSession(item::getPickupDelay) &&
                BridgeTest.rejectsSession(item::getUniqueId) && BridgeTest.rejectsSession(item::getOwner) &&
                BridgeTest.rejectsSession(item::getThrower),"hopper and ground item expire together");
    }
    private void exercise() {
        var hopper=storage(StorageType.HOPPER,0,STACK);
        var push=new HopperMove(hopper,storage(StorageType.CHEST,1,StackData.EMPTY),ONE,true);
        var pull=new HopperMove(storage(StorageType.BARREL,-1,STACK),hopper,ONE,false);
        var entity=new EntityInfo(new UUID(0,51),"minecraft:item",51,
                new Position("minecraft:overworld",0.5,71,0.5,0,0),null,0,0,0);
        var ground=new HopperPickup(hopper,entity,STACK,0,host.user,new UUID(0,52));
        // Forge can sample the same entity again with a different velocity.
        var resampled=new EntityInfo(new UUID(0,51),entity.key(),51,entity.position(),null,0,0.125,0);
        var player=new Pickup(host.user,resampled,STACK,0,0,ground.owner(),ground.thrower());
        var other=new EntityInfo(new UUID(0,53),entity.key(),53,
                new Position("minecraft:overworld",2.5,71,0.5,0,0),null,0,0,0);
        var otherGround=new HopperPickup(storage(StorageType.HOPPER,2,STACK),other,STACK,32767,null,null);
        var otherPlayer=new Pickup(host.user,other,STACK,0,0,null,null);
        // The same chest position can be sampled again with different contents.
        var chest=storage(StorageType.CHEST,1,STACK);
        var intoChest=new HopperMove(otherGround.inventory(),chest,ONE,true);
        var fromChest=new HopperMove(chest,otherGround.inventory(),ONE,false);
        var unrelated=new HopperMove(otherGround.inventory(),storage(StorageType.CHEST,3,StackData.EMPTY),ONE,true);
        var moveInterest=new ArrayList<Boolean>();
        host.require(!runtime.interestedInHopperMove() && !runtime.interestedInHopperPickup() &&
                runtime.hopperMove(push) && runtime.hopperPickup(ground),"unobserved hopper operations pass through");
        try {
            watch(InventoryMoveItemEvent.class);
            host.require(runtime.interestedInHopperMove() && !runtime.interestedInHopperPickup(),"move handler only");
            watchLater(InventoryMoveItemEvent.class);
            move(push,true,e->{ HandlerList.unregisterAll(later);return true; });
            move(pull,false,e->{ e.setCancelled(true);return true; });
            move(push,false,e->{ var edit=e.getItem();edit.setAmount(2);e.setItem(edit);return true; });
            move(pull,false,e->{ e.setItem(new ItemStack(Material.APPLE));return true; });
            move(push,false,e->{ e.setItem(new ItemStack(Material.DIAMOND));return true; }); // Strips the tag.
            move(pull,true,e->true);
            doubleChest(hopper);
            move(push,true,e->{
                HandlerList.unregisterAll(this);
                moveInterest.add(runtime.interestedInHopperMove());
                return !runtime.hopperMove(push) && !runtime.hopperMove(pull) &&
                        !runtime.hopperMove(intoChest) && !runtime.hopperMove(fromChest) &&
                        !runtime.hopperPickup(ground) && runtime.hopperMove(unrelated);
            });
            host.require(moveInterest.equals(List.of(false)),
                    "HOPPER_MOVE_INTEREST_AFTER_UNREGISTER last move listener detached during transfer");
            host.require(!runtime.interestedInHopperMove() && runtime.hopperMove(push) &&
                    runtime.hopperMove(pull) && runtime.hopperMove(intoChest) && runtime.hopperPickup(ground),
                    "both transfer endpoints released after listener removal");
            watch(InventoryPickupItemEvent.class);
            host.require(!runtime.interestedInHopperMove() && runtime.interestedInHopperPickup() &&
                    !runtime.interestedInPickup(),"hopper pickup handler only");
            watchLater(InventoryPickupItemEvent.class);
            pickup(ground,true,e->{ HandlerList.unregisterAll(later);return true; });
            pickup(ground,false,e->{ e.setCancelled(true);return true; });
            // The opposite native hook must stay active even without its own listeners.
            pickup(ground,true,e->runtime.interestedInPickup() && runtime.interestedInHopperPickup() &&
                    runtime.pickup(player).cancelled() && !runtime.pickup(otherPlayer).cancelled());
            pickup(otherGround,true,e->true);
            pickup(ground,true,e->{
                HandlerList.unregisterAll(this);
                moveInterest.add(runtime.interestedInHopperMove());
                // Vary the inventory and item independently to exercise both guards.
                var sameItem=new HopperPickup(otherGround.inventory(),resampled,STACK,0,ground.owner(),ground.thrower());
                var sameHopper=new HopperPickup(hopper,other,STACK,32767,null,null);
                return runtime.interestedInPickup() && runtime.interestedInHopperPickup() &&
                        !runtime.hopperPickup(sameItem) && !runtime.hopperPickup(sameHopper) &&
                        runtime.pickup(player).cancelled() && runtime.hopperPickup(otherGround) &&
                        !runtime.hopperMove(push) && !runtime.hopperMove(pull) && runtime.hopperMove(unrelated);
            });
            host.require(moveInterest.equals(List.of(false,false)),
                    "HOPPER_MOVE_INTEREST_DURING_PICKUP pickup alone must not request move events");
            host.require(!runtime.interestedInHopperMove() && !runtime.interestedInHopperPickup() &&
                    !runtime.interestedInPickup() && runtime.hopperMove(push) && runtime.hopperPickup(ground) &&
                    !runtime.pickup(player).cancelled(),"pickup releases its inventory and item after listener removal");
            watch(EntityPickupItemEvent.class);
            host.require(runtime.interestedInPickup() && !runtime.interestedInHopperPickup(),"player pickup handler only");
            fire(EntityPickupItemEvent.class,()->!runtime.pickup(player).cancelled(),true,
                    e->runtime.interestedInPickup() && runtime.interestedInHopperPickup() &&
                            !runtime.hopperPickup(ground) && runtime.hopperPickup(otherGround));
            watch(InventoryPickupItemEvent.class);
            pickup(ground,true,e->!runtime.hopperPickup(ground) && runtime.pickup(player).cancelled());
            fire(EntityPickupItemEvent.class,()->!runtime.pickup(player).cancelled(),true,
                    e->entity.id().equals(e.getItem().getUniqueId()) && !runtime.hopperPickup(ground));
            pickup(ground,true,e->true);
        } finally {
            HandlerList.unregisterAll(later);
            HandlerList.unregisterAll(this);
        }
        host.require(!runtime.interestedInHopperMove() && !runtime.interestedInHopperPickup() &&
                !runtime.interestedInPickup(),"all temporary pickup and transfer handlers detached");
    }
}

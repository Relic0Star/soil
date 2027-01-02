package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.lang.reflect.Method;
import java.util.*;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;

/** The legacy and current handler lists share one short-lived, detached item.
 * Only the pickup delay is writable, including on a cancelled pickup. */
@SuppressWarnings("deprecation")
final class Pickups {
    private final Map<UUID,View> pending=new HashMap<>();
    private final Set<UUID> sources=new HashSet<>();

    boolean interested() {
        return !sources.isEmpty() || Events.listening(PlayerPickupItemEvent.getHandlerList()) ||
                Events.listening(EntityPickupItemEvent.getHandlerList());
    }

    boolean hopperInterested() {
        return !sources.isEmpty() || Events.listening(InventoryPickupItemEvent.getHandlerList());
    }

    boolean collect(GameApi api,HopperPickup input) {
        var id=input.item().id();
        if (sources.contains(id)) return false;
        if (!Events.listening(InventoryPickupItemEvent.getHandlerList()) || api.itemType(input.stack())==null) return true;
        var view=new View(api,null,input.item(),input.stack(),input.delay(),input.owner(),input.thrower());
        sources.add(id);
        try (var storage=new StorageInventory(api,input.inventory())) {
            var item=PluginAccess.proxy(Item.class,"SoilHopperPickup{"+id+"}",view);
            var event=new InventoryPickupItemEvent(storage.inventory,item);
            return api.runtime.forward(event) && !event.isCancelled();
        } finally {
            view.retire();
            sources.remove(id);
        }
    }

    void retire(UUID player) {
        var view=pending.get(player);
        if (view!=null) view.retire();
    }

    void stop() { pending.values().forEach(View::retire); }

    PickupResult fire(GameApi api,Pickup input,java.util.function.BooleanSupplier current) {
        var id=input.player();
        var source=input.item().id();
        var player=api.current(id);
        if (player==null || pending.containsKey(id) || sources.contains(source))
            return new PickupResult(true,input.delay());
        if (!interested() || api.itemType(input.stack())==null) return new PickupResult(false,input.delay());
        var view=new View(api,player,input.item(),input.stack(),input.delay(),input.owner(),input.thrower());
        pending.put(id,view);
        sources.add(source);
        try {
            var item=PluginAccess.proxy(Item.class,"SoilPickup{"+source+"}",view);
            if (Events.listening(PlayerPickupItemEvent.getHandlerList())) {
                var event=new PlayerPickupItemEvent(player,item,input.remaining());
                boolean delivered=api.runtime.forward(event,view::live);
                if (!view.live()) return new PickupResult(true,input.delay());
                if (!delivered || event.isCancelled()) return new PickupResult(true,view.delay);
                // A synchronous mod callback may replace the source or alter
                // capacity. Do not publish an obsolete offer to the next list.
                if (!current.getAsBoolean() || !view.live()) return new PickupResult(true,input.delay());
            }
            boolean cancelled=false;
            if (Events.listening(EntityPickupItemEvent.getHandlerList())) {
                var event=new EntityPickupItemEvent(player,item,input.remaining());
                cancelled=!api.runtime.forward(event,view::live) || event.isCancelled();
            }
            return view.live() ? new PickupResult(cancelled,view.delay) : new PickupResult(true,input.delay());
        } finally {
            view.retire();
            sources.remove(source);
            pending.remove(id,view);
        }
    }

    private static final class View implements PluginAccess.Adapter {
        private GameApi api;
        private Player player;
        private EntityInfo item;
        private StackData stack;
        private final UUID owner,thrower;
        private int delay;
        View(GameApi api,Player player,EntityInfo item,StackData stack,int delay,UUID owner,UUID thrower) {
            this.api=api;
            this.player=player;
            this.item=item;
            this.stack=stack;
            this.delay=delay;
            this.owner=owner;
            this.thrower=thrower;
        }
        boolean live() {
            return api!=null && (player==null || api.current(player.getUniqueId())==player &&
                    !api.runtime.locked(player.getUniqueId()));
        }
        void retire() {
            api=null;
            player=null;
            item=null;
            stack=null;
        }
        @Override public Object call(Object proxy,Method method,Object[] args) throws Throwable {
            var current=api;
            if (current==null) throw new IllegalStateException("Retired pickup item");
            current.owner();
            if (!live()) throw new IllegalStateException("Retired pickup item");
            return switch (method.getName()) {
                case "getItemStack" -> current.stack(stack);
                case "getOwner" -> owner;
                case "getThrower" -> thrower;
                case "getPickupDelay" -> delay;
                case "setPickupDelay" -> {
                    if (player==null) throw new UnsupportedOperationException("Read-only hopper pickup");
                    int value=(int)args[0];
                    if (value<0 || value>Short.MAX_VALUE) throw new IllegalArgumentException("Invalid pickup delay");
                    delay=value;
                    yield null;
                }
                case "setItemStack","setOwner","setThrower","remove" ->
                        throw new UnsupportedOperationException("Read-only pickup item");
                default -> current.entityValue(item,proxy,method,args);
            };
        }
    }
}

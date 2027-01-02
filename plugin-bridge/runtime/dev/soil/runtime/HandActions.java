package dev.soil.runtime;

import dev.soil.contract.Bridge.HandSwap;
import dev.soil.contract.Bridge.StackData;
import java.lang.reflect.Method;
import java.util.*;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;

/** Main-thread hotbar decisions. Only one packet may own the selected
 * slot of a connection during a synchronous callback. */
final class HandActions {
    private final Map<UUID,Action> pending=new HashMap<>();

    boolean drops(UUID id) { return pending.containsKey(id) || Events.listening(PlayerDropItemEvent.getHandlerList()); }
    boolean swaps(UUID id) { return pending.containsKey(id) || Events.listening(PlayerSwapHandItemsEvent.getHandlerList()); }
    boolean selections(UUID id) { return pending.containsKey(id) || Events.listening(PlayerItemHeldEvent.getHandlerList()); }

    void retire(UUID id) {
        var action=pending.get(id);
        if (action!=null) action.retire();
    }
    void stop() { pending.values().forEach(Action::retire); }

    boolean denyHeld(GameApi api,UUID id,int previous,int next) {
        var player=api.current(id);
        if (player==null || pending.containsKey(id)) return true;
        if (previous==next || !selections(id)) return false;
        var action=new Action(api,player,null);
        pending.put(id,action);
        try {
            var event=new PlayerItemHeldEvent(player,previous,next);
            return !api.runtime.forward(event,action::live) || event.isCancelled() || !action.live();
        } finally {
            action.retire();
            pending.remove(id,action);
        }
    }

    boolean denyDrop(GameApi api,UUID id,StackData stack) {
        var player=api.current(id);
        if (player==null || pending.containsKey(id)) return true;
        if (!drops(id) || api.itemType(stack)==null) return false;
        var action=new Action(api,player,stack);
        pending.put(id,action);
        try {
            var preview=PluginAccess.proxy(Item.class,"SoilDropPreview",action);
            var event=new PlayerDropItemEvent(player,preview);
            return !api.runtime.forward(event,action::live) || event.isCancelled() || !action.live();
        } finally {
            action.retire();
            pending.remove(id,action);
        }
    }

    HandSwap swap(GameApi api,UUID id,HandSwap proposal) {
        var player=api.current(id);
        if (player==null || pending.containsKey(id)) return null;
        if (!swaps(id)) return proposal;
        var action=new Action(api,player,null);
        pending.put(id,action);
        try {
            var event=new PlayerSwapHandItemsEvent(player,api.stack(proposal.main()),api.stack(proposal.off()));
            if (!api.runtime.forward(event,action::live) || event.isCancelled() || !action.live()) return null;
            var main=event.getMainHandItem();
            var off=event.getOffHandItem();
            if (invalid(main) || invalid(off)) return null;
            var result=new HandSwap(api.encode(main),api.encode(off));
            return action.live() ? result : null;
        } finally {
            action.retire();
            pending.remove(id,action);
        }
    }

    private static boolean invalid(ItemStack item) {
        return item!=null && !item.getType().isAir() && (item.getAmount()<0 || item.getAmount()>item.getMaxStackSize());
    }

    // No ItemEntity exists before removal. Do not invent entity IDs, locations
    // or persistent state. A retained preview holds no live server reference.
    private static final class Action implements PluginAccess.Adapter {
        private GameApi api;
        private Player player;
        private StackData offered;
        Action(GameApi api,Player player,StackData offered) {
            this.api=api;
            this.player=player;
            this.offered=offered;
        }
        boolean live() {
            return api!=null && api.current(player.getUniqueId())==player && !api.runtime.locked(player.getUniqueId());
        }
        void retire() { api=null;player=null;offered=null; }
        @Override public Object call(Object proxy,Method method,Object[] args) throws Throwable {
            var current=api;
            if (current==null) throw new IllegalStateException("Retired drop preview");
            current.owner();
            if (!live()) throw new IllegalStateException("Retired drop preview");
            return switch (method.getName()) {
                case "getItemStack" -> current.stack(offered);
                case "getThrower" -> player.getUniqueId();
                default -> PluginAccess.fallback(proxy,method,args);
            };
        }
    }
}

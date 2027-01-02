package dev.soil.runtime;

import dev.soil.contract.Bridge.EntityUse;
import dev.soil.contract.Bridge.StackData;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction;
import java.lang.reflect.Method;
import java.util.*;
import org.bukkit.Material;
import org.bukkit.Rotation;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.*;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** One action per player, with separate handler lists for each phase. */
final class EntityUses {
    private static final EquipmentSlot[] SLOTS={EquipmentSlot.HAND,EquipmentSlot.OFF_HAND,EquipmentSlot.FEET,
            EquipmentSlot.LEGS,EquipmentSlot.CHEST,EquipmentSlot.HEAD};
    private final GameApi api;
    private final Map<UUID,View> pending=new HashMap<>();
    private boolean stopped;

    EntityUses(GameApi api) { this.api=api; }

    private static boolean listening(boolean precise) {
        return Events.listening(precise ? PlayerInteractAtEntityEvent.getHandlerList() :
                PlayerInteractEntityEvent.getHandlerList());
    }
    boolean interested(UUID player,boolean precise) {
        return !stopped && (pending.containsKey(player) || listening(precise));
    }
    boolean interestedInStand(UUID player) {
        return !stopped && (pending.containsKey(player) || Events.listening(PlayerArmorStandManipulateEvent.getHandlerList()));
    }
    boolean interestedInFrame(UUID player) {
        return !stopped && (pending.containsKey(player) || Events.listening(PlayerItemFrameChangeEvent.getHandlerList()));
    }
    void retire(UUID id) {
        var view=pending.get(id);
        if (view!=null) view.retire();
    }
    void stop() {
        stopped=true;
        pending.values().forEach(View::retire);
    }
    boolean use(EntityUse input,int slot,StackData held) {
        return use(input,slot,held,null);
    }
    boolean changeFrame(EntityUse input,StackData proposed,boolean place) {
        var shown=input.items().get(0);
        if (input.hit()!=null || proposed.amount()<=0 || place!=(shown.amount()==0) ||
                !place && !proposed.equals(shown) || !("minecraft:item_frame".equals(input.target().key()) ||
                        "minecraft:glow_item_frame".equals(input.target().key()))) return false;
        return use(input,-1,proposed,place ? ItemFrameChangeAction.PLACE : ItemFrameChangeAction.ROTATE);
    }
    private boolean use(EntityUse input,int slot,StackData held,ItemFrameChangeAction change) {
        api.owner();
        var id=input.player();
        if (stopped || pending.containsKey(id) || api.runtime.locked(id)) return false;
        var player=api.current(id);
        if (player==null) return false;
        var hit=input.hit();
        if (change!=null) {
            if (!Events.listening(PlayerItemFrameChangeEvent.getHandlerList()) || api.itemType(held)==null) return true;
        } else if (held!=null) {
            if (slot<0 || slot>=SLOTS.length || hit==null || !"minecraft:armor_stand".equals(input.target().key())) return false;
            if (!Events.listening(PlayerArmorStandManipulateEvent.getHandlerList())) return true;
            // The general interaction already ran. Opaque equipment must stay in Forge, never be presented as air.
            var worn=input.items().get(slot);
            if (held.amount()>0 && api.itemType(held)==null || worn.amount()>0 && api.itemType(worn)==null) return true;
        } else if (!listening(hit!=null)) return true;
        Class<? extends Entity> type=switch (input.target().key()) {
            case "minecraft:item_frame" -> ItemFrame.class;
            case "minecraft:glow_item_frame" -> GlowItemFrame.class;
            case "minecraft:armor_stand" -> ArmorStand.class;
            default -> null;
        };
        if (type==null) return true;
        var view=new View(api,player,input,type);
        pending.put(id,view);
        try {
            if (change!=null) {
                var event=new PlayerItemFrameChangeEvent(player,(ItemFrame)view.entity,view.stack(held),change);
                if (!api.runtime.forward(event,view::live) || event.isCancelled() || !view.live()) return false;
                // Keep the native stack and its capabilities. A different proposal cannot be written losslessly.
                var item=event.getItemStack();
                return held.equals(api.encode(item)) && !event.isCancelled() && event.getItemStack()==item && view.live();
            }
            var hand=input.offHand() ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
            PlayerInteractEntityEvent event;
            if (held!=null) {
                event=new PlayerArmorStandManipulateEvent(player,(ArmorStand)view.entity,view.stack(held),
                        view.item(slot),SLOTS[slot],hand);
            } else if (hit==null) event=new PlayerInteractEntityEvent(player,view.entity,hand);
            else event=new PlayerInteractAtEntityEvent(player,view.entity,new Vector(hit.x(),hit.y(),hit.z()),hand);
            return api.runtime.forward(event,view::live) && !event.isCancelled() && view.live();
        } finally {
            view.retire();
            pending.remove(id,view);
        }
    }

    private static final class View implements PluginAccess.Adapter {
        private volatile GameApi api;
        private Player player;
        private EntityUse input;
        private final Entity entity;
        private EntityEquipment equipment;

        View(GameApi api,Player player,EntityUse input,Class<? extends Entity> type) {
            this.api=api;
            this.player=player;
            this.input=input;
            entity=PluginAccess.proxy(type,"SoilEntityUse{"+input.target().id()+"}",this);
        }
        boolean live() {
            var current=api;
            if (current==null) return false;
            var id=input.player();
            if (current.current(id)!=player || current.runtime.locked(id)) retire();
            return api!=null;
        }
        void retire() { api=null;player=null;input=null;equipment=null; }

        // Resolve only the requested slot. An opaque stack must not hide the entity from listeners.
        private ItemStack item(int index) {
            return stack(input.items().get(index));
        }
        private ItemStack stack(StackData data) {
            var stack=api.stack(data);
            return stack==null ? new ItemStack(Material.AIR) : stack;
        }
        @Override public Object call(Object proxy,Method method,Object[] args) throws Throwable {
            var current=api;
            if (current==null) throw new IllegalStateException("Retired interaction target");
            current.owner();
            if (!live()) throw new IllegalStateException("Retired interaction target");
            return switch (method.getName()) {
                case "getUniqueId","getEntityId","getWorld","getLocation","getVelocity","getType" ->
                        current.entityValue(input.target(),proxy,method,args);
                case "getFacing" -> BlockFace.valueOf(input.facing());
                case "getAttachedFace" -> BlockFace.valueOf(input.facing()).getOppositeFace();
                case "getRotation" -> Rotation.values()[input.rotation()];
                case "getEquipment" -> {
                    if (equipment==null) equipment=PluginAccess.proxy(EntityEquipment.class,"SoilStandEquipment",this);
                    yield equipment;
                }
                case "getHolder" -> entity;
                case "getItem" -> item(args.length==0 ? 0 : switch ((EquipmentSlot)args[0]) {
                    case HAND -> 0;
                    case OFF_HAND -> 1;
                    case FEET -> 2;
                    case LEGS -> 3;
                    case CHEST -> 4;
                    case HEAD -> 5;
                });
                case "getItemInHand","getItemInMainHand" -> item(0);
                case "getItemInOffHand" -> item(1);
                case "getBoots" -> item(2);
                case "getLeggings" -> item(3);
                case "getChestplate" -> item(4);
                case "getHelmet" -> item(5);
                case "getArmorContents" -> new ItemStack[]{item(2),item(3),item(4),item(5)};
                default -> throw new UnsupportedOperationException("Read-only interaction target: "+method.getName());
            };
        }
    }
}

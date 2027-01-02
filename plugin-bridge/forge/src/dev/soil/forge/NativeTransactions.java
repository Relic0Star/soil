package dev.soil.forge;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.StackData;
import dev.soil.forge.mixin.NativeDragAccess;
import java.lang.ref.WeakReference;
import java.util.*;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import org.slf4j.LoggerFactory;

/** Consult Bukkit on the server thread. A successful decision leaves all native writes to vanilla. */
final class NativeTransactions {
    private final ForgeHost host;
    private final Bridge runtime;
    private final Set<ServerPlayer> handling=Collections.newSetFromMap(new IdentityHashMap<>());
    // A listener can unregister while cancelling. Keep the correction on that menu only.
    private final Set<AbstractContainerMenu> corrected=Collections.newSetFromMap(new WeakHashMap<>());
    // Vanilla writes can trigger a nested click. Match the original packet and menu.
    private final Map<ServerboundContainerClickPacket,WeakReference<AbstractContainerMenu>> swaps=new WeakHashMap<>();
    NativeTransactions(ForgeHost host,Bridge runtime) { this.host=host;this.runtime=runtime; }

    boolean denyOpen(ServerPlayer player,AbstractContainerMenu candidate) {
        if (!NativeStorage.supports(candidate) || !candidate.getCarried().isEmpty()) return false;
        boolean observe=runtime.interestedInChestOpen() || handling.contains(player);
        if (!observe && !runtime.interestedInChestClose()) return false;
        var storage=NativeStorage.resolve(host,player,candidate);
        if (storage==null) {
            if (!NativeStorage.invalidCandidate(host,player,candidate)) return false;
            NativeStorage.undoOpen(host,player,candidate,player.isSpectator());
            return true;
        }
        if (!observe) return false;
        var previous=player.containerMenu;
        var connection=player.connection;
        var level=player.serverLevel();
        var mode=player.gameMode.getGameModeForPlayer();
        int counter=player.containerCounter;
        boolean spectator=player.isSpectator();
        if (handling.add(player)) {
            try {
                var before=storage.snapshot(host,player);
                if (host.withChest(before,storage,()->runtime.chestOpening(before)) &&
                        player.connection==connection && PacketHooks.currentPlayer(player) && player.isAlive() &&
                        player.containerMenu==previous && player.containerCounter==counter && player.serverLevel()==level &&
                        player.gameMode.getGameModeForPlayer()==mode && !runtime.locked(player.getUUID()) &&
                        storage.equals(NativeStorage.resolve(host,player,candidate)) && candidate.stillValid(player))
                    return false;
            } catch (RuntimeException | LinkageError failure) {
                LoggerFactory.getLogger("SoilPlugins").warn("Native inventory open failed",failure);
            } finally { handling.remove(player); }
        }
        NativeStorage.undoOpen(host,player,candidate,spectator);
        return true;
    }

    boolean denyClick(ServerGamePacketListenerImpl listener,ServerboundContainerClickPacket packet) {
        var player=listener.player;
        var menu=player.containerMenu;
        if (!NativeStorage.supports(menu)) return false;
        if (handling.contains(player)) return true;
        boolean stale=packet.getStateId()!=menu.getStateId();
        boolean waiting=stale && corrected.contains(menu);
        if (!stale) corrected.remove(menu);
        boolean quick=packet.getClickType()==ClickType.QUICK_CRAFT;
        var drag=(NativeDragAccess)menu;
        if (!waiting) {
            // While a gesture is in progress, a non-drag packet only resets it.
            if (!quick && drag.soil$quickStatus()!=0) return false;
            if (quick && (AbstractContainerMenu.getQuickcraftHeader(packet.getButtonNum())!=2 ||
                    drag.soil$quickStatus()!=1 || drag.soil$quickSlots().isEmpty() || menu.getCarried().isEmpty()))
                return false;
        }
        boolean spread=quick && drag.soil$quickSlots().size()>1;
        boolean lostMode=quick && drag.soil$quickType()==2 && !player.getAbilities().instabuild;
        if (!waiting && !lostMode && (spread ? !runtime.interestedInChestDrag() : !runtime.interestedInChestClick()))
            return false;
        var storage=NativeStorage.resolve(host,player,menu);
        if (storage==null) return false;
        if (!current(listener,player) || packet.getContainerId()!=menu.containerId) return true;
        boolean swapHand=packet.getClickType()==ClickType.SWAP && packet.getButtonNum()==40;
        if (lostMode || stale) {
            repair(listener,storage,swapHand);
            return true;
        }
        ItemStack offhand=null;
        handling.add(player);
        try {
            var level=player.serverLevel();
            var mode=player.gameMode.getGameModeForPlayer();
            int state=menu.getStateId(),version=player.getInventory().getTimesChanged();
            var before=storage.snapshot(host,player);
            if (before.cursor().nativeOnly()) return false;
            // The cursor, current stack and all possible shift/double-click
            // destinations are server-owned. Never compare against client input.
            var slots=new ItemStack[menu.slots.size()];
            for (int i=0;i<slots.length;i++) slots[i]=menu.getSlot(i).getItem().copy();
            var cursor=menu.getCarried().copy();
            offhand=player.getOffhandItem().copy();
            boolean allow;
            if (spread) {
                var selected=Set.copyOf(drag.soil$quickSlots());
                int type=drag.soil$quickType();
                var preview=NativeDragPlan.preview(host,player,menu,type,selected);
                if (preview==null) return false;
                allow=host.withChest(before,storage,()->runtime.chestDrag(before,preview)) && drag.soil$quickStatus()==1 &&
                        drag.soil$quickType()==type && selected.equals(drag.soil$quickSlots());
            } else {
                // A one-slot gesture becomes PICKUP inside doClick without a second packet.
                var action=quick ? ClickType.PICKUP : packet.getClickType();
                int raw=quick ? drag.soil$quickSlots().iterator().next().index : packet.getSlotNum();
                int button=quick ? drag.soil$quickType() : packet.getButtonNum();
                if (raw!=AbstractContainerMenu.SLOT_CLICKED_OUTSIDE && (raw<0 || raw>=slots.length)) return false;
                var clicked=raw<0 ? StackData.EMPTY : host.stackData(menu.getSlot(raw).getItem());
                var swap=StackData.EMPTY;
                if (action==ClickType.SWAP) {
                    if (button!=40 && (button<0 || button>8)) return false;
                    swap=host.stackData(player.getInventory().getItem(button));
                }
                if (clicked.nativeOnly() || swap.nativeOnly()) return false;
                var click=new Bridge.MenuClick(player.getUUID(),menu.containerId,raw,button,
                        action.name(),before.cursor(),clicked,swap,player.getAbilities().instabuild);
                allow=host.withChest(before,storage,()->runtime.chestClick(before,click));
            }
            if (allow && player.isAlive() && current(listener,player) && player.containerMenu==menu && player.serverLevel()==level &&
                    player.gameMode.getGameModeForPlayer()==mode && state==menu.getStateId() &&
                    version==player.getInventory().getTimesChanged() &&
                    storage.equals(NativeStorage.resolve(host,player,menu)) && menu.stillValid(player) &&
                    ItemStack.matches(cursor,menu.getCarried()) && ItemStack.matches(offhand,player.getOffhandItem()) &&
                    unchanged(menu,slots)) {
                if (swapHand) swaps.put(packet,new WeakReference<>(menu));
                return false;
            }
        } catch (RuntimeException | LinkageError failure) {
            LoggerFactory.getLogger("SoilPlugins").warn("Native inventory transaction failed",failure);
        } finally { handling.remove(player); }
        if (listener.player==player)
            repair(listener,storage,swapHand || offhand!=null && !ItemStack.matches(offhand,player.getOffhandItem()));
        return true;
    }

    // The packet handler has not suppressed updates or accepted predictions yet.
    private void repair(ServerGamePacketListenerImpl listener,NativeStorage storage,boolean offhand) {
        var player=listener.player;
        var menu=storage.menu();
        ((NativeDragAccess)menu).soil$resetDrag();
        if (current(listener,player)) {
            if (player.containerMenu==menu) {
                if (storage.equals(NativeStorage.resolve(host,player,menu)) && player.isAlive() && menu.stillValid(player)) {
                    corrected.add(menu);
                    menu.sendAllDataToRemote();
                } else player.closeContainer(); // never read newly attached or unloaded storage to repair a prediction
            }
            if (!current(listener,player)) return;
            if (player.containerMenu==player.inventoryMenu) player.inventoryMenu.sendAllDataToRemote();
            if (offhand) syncOffhand(listener);
        }
    }

    void afterClick(ServerGamePacketListenerImpl listener,ServerboundContainerClickPacket packet) {
        var p=listener.player;
        var submitted=swaps.remove(packet);
        if (submitted!=null && submitted.get()==p.containerMenu && current(listener,p) &&
                NativeStorage.resolve(host,p,p.containerMenu)!=null) syncOffhand(listener);
    }

    private static void syncOffhand(ServerGamePacketListenerImpl listener) {
        listener.send(new ClientboundContainerSetSlotPacket(-2,0,40,listener.player.getOffhandItem()));
    }

    private boolean current(ServerGamePacketListenerImpl listener,ServerPlayer player) {
        return player.connection==listener && PacketHooks.currentPlayer(player) && !runtime.locked(player.getUUID());
    }
    private static boolean unchanged(AbstractContainerMenu menu,ItemStack[] before) {
        for (int i=0;i<before.length;i++) if (!ItemStack.matches(before[i],menu.getSlot(i).getItem())) return false;
        return true;
    }
}

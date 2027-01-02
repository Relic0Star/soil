package dev.soil.forge;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.StackData;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.world.item.ItemStack;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import org.slf4j.LoggerFactory;

/** Runs after the vanilla thread, spectator, window and slot checks. Never imports client stacks. */
final class MenuTransactions {
    private MenuTransactions() {}

    static boolean rejectMenuClose(ForgeHost host,ServerGamePacketListenerImpl listener,ServerboundContainerClosePacket packet) {
        var player=listener.player;
        return player.containerMenu instanceof ForgeMenus.PluginMenu menu &&
                (packet.getContainerId()!=menu.containerId || !host.menus.active(player,menu));
    }

    static boolean rejectCreativeSlot(ForgeHost host,ServerGamePacketListenerImpl listener) {
        var player=listener.player;
        if (!(player.containerMenu instanceof ForgeMenus.PluginMenu menu)) return false;
        if (host.menus.active(player,menu)) menu.sendAllDataToRemote();
        return true;
    }

    static boolean menuClick(ForgeHost host,ServerGamePacketListenerImpl listener,ServerboundContainerClickPacket packet) {
        var player=listener.player;
        if (!(player.containerMenu instanceof ForgeMenus.PluginMenu menu)) return false;
        var menus=host.menus;
        boolean repair=true;
        try {
            if (!menus.active(player,menu) || packet.getContainerId()!=menu.containerId ||
                    packet.getStateId()!=menu.getStateId()) {
                menu.drag.reset();
                return true;
            }
            boolean applied;
            menu.suppressRemoteUpdates();
            try {
                if (packet.getClickType()==ClickType.QUICK_CRAFT) {
                    var phase=menu.drag.handle(host,menus,player,menu,packet.getSlotNum(),packet.getButtonNum(),
                            (raw,button)->click(host,player,menu,raw,button,ClickType.PICKUP));
                    if (phase==MenuDragPlan.Result.PENDING) {
                        repair=false;
                        return true;
                    }
                    applied=phase==MenuDragPlan.Result.APPLIED;
                } else {
                    menu.drag.reset();
                    applied=click(host,player,menu,packet.getSlotNum(),packet.getButtonNum(),packet.getClickType());
                }
            } finally { menu.resumeRemoteUpdates(); }
            if (applied && menus.active(player,menu) && acknowledge(menu,packet)) {
                menu.broadcastChanges();
                repair=false;
            }
        } catch (RuntimeException | LinkageError failure) {
            menu.drag.reset();
            LoggerFactory.getLogger("SoilPlugins").warn("Plugin menu transaction failed",failure);
        } finally {
            if (player.connection==listener && listener.isAcceptingMessages() && host.find(player.getUUID())==player) {
                if (repair) {
                    if (menus.active(player,menu)) menu.sendAllDataToRemote();
                    else if (player.containerMenu==player.inventoryMenu) player.inventoryMenu.sendAllDataToRemote();
                }
                // A chest window does not contain the player's offhand.
                if (packet.getClickType()==ClickType.SWAP && packet.getButtonNum()==40 &&
                        menus.bridge!=null && !menus.bridge.locked(player.getUUID()))
                    listener.send(new ClientboundContainerSetSlotPacket(-2,0,40,player.getOffhandItem()));
            }
        }
        return true;
    }

    // Keep the state ID stable for correctly predicted consecutive actions. Only
    // server-owned copies enter the remote cache. Unreported deltas still broadcast.
    private static boolean acknowledge(ForgeMenus.PluginMenu menu,ServerboundContainerClickPacket packet) {
        var predicted=packet.getChangedSlots();
        if (!ItemStack.matches(menu.getCarried(),packet.getCarriedItem()) || predicted.size()>menu.slots.size()) return false;
        for (int raw:predicted.keySet()) {
            if (raw<0 || raw>=menu.slots.size() || !ItemStack.matches(menu.getSlot(raw).getItem(),predicted.get(raw)))
                return false;
        }
        for (int raw:predicted.keySet()) menu.setRemoteSlot(raw,menu.getSlot(raw).getItem());
        menu.setRemoteCarried(menu.getCarried().copy());
        return true;
    }

    private static boolean click(ForgeHost host,ServerPlayer player,ForgeMenus.PluginMenu menu,int raw,int button,ClickType action) {
        var menus=host.menus;
        boolean outside=raw==AbstractContainerMenu.SLOT_CLICKED_OUTSIDE;
        if (!outside && (raw<0 || raw>=menu.slots.size())) return false;
        var current=outside ? StackData.EMPTY : menus.transferable(menu.getSlot(raw).getItem());
        var cursor=menus.transferable(menu.getCarried());
        var swap=StackData.EMPTY;
        if (action==ClickType.SWAP) {
            if (button!=40 && (button<0 || button>8)) return false;
            swap=menus.transferable(player.getInventory().getItem(button));
        }
        if (cursor.nativeOnly() || current.nativeOnly() || swap.nativeOnly()) return false;
        // A bundle's secondary action can combine two valid tags into an unrepresentable one.
        if (!outside && action==ClickType.PICKUP && button==1 &&
                (cursor.key().equals("minecraft:bundle") || current.key().equals("minecraft:bundle"))) return false;
        long revision=menus.revision(player,menu);
        int inventoryVersion=player.getInventory().getTimesChanged();
        if (revision<0 || !MenuCounts.allowed(host,player,menu,raw,button,action,current,cursor) ||
                !menus.bridge.menuClick(new Bridge.MenuClick(player.getUUID(),menu.token,raw,button,
                action.name(),cursor,current,swap,player.getAbilities().instabuild))) return false;
        // A listener may take over the transaction. Preserve any edits it made and skip the vanilla move.
        if (menus.revision(player,menu)!=revision || player.getInventory().getTimesChanged()!=inventoryVersion ||
                !cursor.equals(host.stackData(menu.getCarried())) ||
                !outside && !current.equals(host.stackData(menu.getSlot(raw).getItem())) ||
                action==ClickType.SWAP && !swap.equals(host.stackData(player.getInventory().getItem(button)))) return false;
        menus.click(player,menu,raw,button,action,current,cursor);
        return true;
    }
}

package dev.soil.runtime;

import dev.soil.contract.Bridge.ClosedChest;
import dev.soil.contract.Bridge.StackData;
import java.util.*;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.*;

/** One native inventory callback. Only vanilla can commit a change to the top inventory. */
final class ChestView extends InventoryView {
    enum Phase { OPEN, ACTION, CLOSE }
    private final GameApi api;
    private final Player player;
    private final ClosedChest chest;
    private final List<StackData> slots;
    private final StorageInventory top;
    final Phase phase;
    private boolean retired,aborted;

    ChestView(GameApi api,Player player,ClosedChest chest,Phase phase) {
        this.api=api;
        this.player=Objects.requireNonNull(player);
        this.chest=chest;
        this.phase=phase;
        check();
        slots=chest.items();
        top=new StorageInventory(api,getType(),chest.location(),slots,this::check,this::viewers);
    }
    void retire() {
        api.owner();
        retired=true;
        top.close();
    }
    boolean active() {
        return !aborted && !retired &&
                (phase==Phase.CLOSE ? api.current(chest.player())==player : api.runtime.activePlayer(chest.player(),player)) &&
                (phase!=Phase.ACTION || api.host.chestCurrent(chest));
    }
    void abort() { aborted=true; }
    void requestClose() {
        check();
        if (phase==Phase.CLOSE || aborted) return;
        aborted=true;
        // An opening menu has not been installed. Cancel it without closing
        // the player's inventory or publishing a close for an unseen window.
        if (phase==Phase.ACTION) api.host.closeChest(chest);
    }
    ItemStack cursor() {
        check();
        return chest.cursor().amount()==0 ? new ItemStack(org.bukkit.Material.AIR) : api.stack(chest.cursor());
    }
    private void check() {
        api.owner();
        if (retired || api.current(chest.player())!=player) throw new IllegalStateException("Retired chest view");
    }
    private static UnsupportedOperationException readOnly() {
        return new UnsupportedOperationException("The native storage snapshot is read-only");
    }
    @Override public Inventory getTopInventory() { check();return top.inventory; }
    @Override public Inventory getBottomInventory() {
        api.owner();
        if (!active()) throw new IllegalStateException("Retired chest view");
        return player.getInventory();
    }
    @Override public Player getPlayer() { check();return player; }
    @Override public InventoryType getType() { check();return InventoryType.valueOf(chest.type().name()); }
    @Override public Component title() { check();return Component.text(chest.title()); }
    @Override public String getTitle() { check();return chest.title(); }
    @Override public String getOriginalTitle() { return getTitle(); }
    @Override public void setTitle(String title) { check();throw readOnly(); }
    @Override public void setItem(int raw,ItemStack item) { check();throw readOnly(); }
    @Override public ItemStack getItem(int raw) {
        check();
        // Paper counts all 41 player slots. These menus expose only storage and the hotbar.
        if (raw>=countSlots()) throw new IllegalArgumentException("Not a native window slot: "+raw);
        if (raw>=slots.size()+36) return null;
        return super.getItem(raw);
    }
    private List<Player> viewers() {
        var viewers=new LinkedHashMap<UUID,Player>();
        // The opener's candidate has not been installed yet. The closing
        // participant also remains part of the view for its last callback.
        if (phase!=Phase.ACTION || active()) viewers.put(chest.player(),player);
        for (var id:api.host.chestViewers(chest)) {
            if (id.equals(chest.player())) continue;
            var other=api.current(id);
            if (other!=null) viewers.putIfAbsent(id,other);
        }
        return List.copyOf(viewers.values());
    }
}

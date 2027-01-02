package dev.soil.forge;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.StackData;
import java.util.Objects;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/** No speculative writes, inventory clones or extra calls to Inventory.add. */
final class ForgePickups {
    private ForgePickups() {}

    // playerTouch caches the old item, type and count before posting Forge's
    // event. Let explicit Forge cancellation and ALLOW stand. A moved source
    // or changed stack needs a fresh touch before entering the normal add path.
    static int post(ServerPlayer player,ItemEntity entity) {
        var connection=player.connection;
        var level=entity.level();
        var origin=player.position();
        var mode=player.gameMode.getGameModeForPlayer();
        var position=entity.position();
        var stack=entity.getItem();
        int count=stack.getCount();
        int result=net.minecraftforge.event.ForgeEventFactory.onItemPickup(entity,player);
        if (result!=0) return result;
        // A Forge listener can switch the player to spectator in place. The
        // old touch is no longer eligible even when neither position changed.
        return player.connection==connection && player.level()==level && player.isAlive() &&
                player.gameMode.getGameModeForPlayer()==mode &&
                origin.equals(player.position()) && entity.level()==level && !entity.isRemoved() &&
                position.equals(entity.position()) && entity.getItem()==stack && stack.getCount()==count ? 0 : -1;
    }

    // Only ordinary stacks that fit one empty slot reach this function. Vanilla
    // merges into existing main or offhand stacks, but only main slots can be
    // allocated. An empty main slot therefore makes the whole stack eligible.
    private static int offered(ServerPlayer player,Inventory inventory,ItemStack stack) {
        int count=stack.getCount();
        if (player.getAbilities().instabuild || inventory.getFreeSlot()>=0) return count;
        if (stack.isDamaged() || !stack.isStackable()) return 0;
        int room=0;
        for (int i=0;i<=Inventory.INVENTORY_SIZE;i++) {
            var at=inventory.getItem(i==Inventory.INVENTORY_SIZE ? Inventory.SLOT_OFFHAND : i);
            if (!at.isEmpty() && ItemStack.isSameItemSameTags(at,stack) && at.isStackable()) {
                room+=Math.max(0,Math.min(at.getMaxStackSize(),inventory.getMaxStackSize())-at.getCount());
                if (room>=count) return count;
            }
        }
        return room;
    }

    static boolean collect(ForgeHost host,Bridge bridge,ServerPlayer player,Inventory inventory,ItemEntity entity,
                           ItemStack stack,PacketHooks.PickupSource source) {
        var id=player.getUUID();
        var connection=player.connection;
        var level=player.serverLevel();
        var target=source.soil$pickupTarget();
        var thrower=source.soil$pickupThrower();
        // Forge cached the stack before firing EntityItemPickupEvent. An
        // earlier mod can replace or remove it without cancelling that event.
        if (!PacketHooks.currentPlayer(player) || !player.isAlive() || player.getInventory()!=inventory ||
                entity.level()!=level || entity.isRemoved() || entity.getItem()!=stack || stack.isEmpty() ||
                source.soil$pickupDelay()!=0 || target!=null && !target.equals(id)) return false;
        var data=host.stackData(stack);
        if (data.nativeOnly() || data.amount()>Math.min(stack.getMaxStackSize(),inventory.getMaxStackSize()))
            return inventory.add(stack);
        int amount=offered(player,inventory,stack);
        if (amount==0) return inventory.add(stack);
        var origin=player.position();
        var position=entity.position();
        var mode=player.gameMode.getGameModeForPlayer();
        var item=ForgeHost.snapshot(entity);
        var proposal=amount==data.amount() ? data : new StackData(data.key(),amount,data.tag());
        // A listener can give an unrelated reward. Rejecting every inventory
        // write would keep the original entity eligible and repeat that reward.
        // Re-evaluate only the identity, eligibility and promised quantity.
        java.util.function.BooleanSupplier current=()->player.connection==connection && PacketHooks.currentPlayer(player) &&
                player.isAlive() && player.level()==level &&
                origin.equals(player.position()) && player.gameMode.getGameModeForPlayer()==mode &&
                player.getInventory()==inventory && !bridge.locked(id) && !entity.isRemoved() &&
                entity.level()==level && position.equals(entity.position()) && entity.getUUID().equals(item.id()) &&
                entity.getId()==item.numericId() && level.getEntity(item.id())==entity &&
                entity.getItem()==stack && data.equals(host.stackData(stack)) && source.soil$pickupDelay()==0 &&
                Objects.equals(target,source.soil$pickupTarget()) && Objects.equals(thrower,source.soil$pickupThrower());
        if (proposal!=data) {
            // A mod can attach a capability to the offered quantity alone.
            // Never expose a lossy preview or replace the real ground stack.
            try { host.stack(proposal); }
            catch (IllegalArgumentException | UnsupportedOperationException unsupported) {
                return current.getAsBoolean() && inventory.add(stack);
            }
            if (!current.getAsBoolean() || offered(player,inventory,stack)!=amount) return false;
        }
        var result=bridge.pickup(new Bridge.Pickup(id,item,proposal,data.amount()-amount,0,target,thrower),
                ()->current.getAsBoolean() && offered(player,inventory,stack)==amount);
        // Only this exact, still eligible player and ground entity may receive
        // a delay write. A cancellation can deliberately put the item on cooldown.
        if (!current.getAsBoolean()) return false;
        if (result.delay()!=0) entity.setPickUpDelay(result.delay());
        if (result.cancelled() || offered(player,inventory,stack)!=amount) return false;
        // Keep the native return value even for partial pickups. It controls
        // the subsequent Forge notification, pickup animation and statistics.
        return inventory.add(stack);
    }
}

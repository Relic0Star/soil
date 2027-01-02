package dev.soil.forge;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.StorageType;
import dev.soil.forge.mixin.BarrelOpeners;
import dev.soil.forge.mixin.ChestHalves;
import dev.soil.forge.mixin.ChestOpeners;
import dev.soil.forge.mixin.DispenserContainer;
import dev.soil.forge.mixin.HopperContainer;
import dev.soil.forge.mixin.StorageLoot;
import java.util.ArrayList;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.properties.ChestType;

/** A vanilla storage menu and the exact block entities used to construct it. */
record NativeStorage(AbstractContainerMenu menu,RandomizableContainerBlockEntity first,ChestBlockEntity second,
                     StorageType type) {
    static boolean loadedIdentity(ForgeHost host,ServerLevel level,RandomizableContainerBlockEntity tile) {
        if (tile.isRemoved() || tile.getLevel()!=level || host.server.getLevel(level.dimension())!=level) return false;
        var pos=tile.getBlockPos();
        var chunk=level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4);
        return chunk!=null && chunk.getBlockEntities().get(pos)==tile && chunk.getBlockState(pos)==tile.getBlockState();
    }

    static boolean loaded(ForgeHost host,ServerLevel level,RandomizableContainerBlockEntity tile) {
        return loadedIdentity(host,level,tile) && ((StorageLoot)tile).soil$pendingLoot()==null;
    }

    static RandomizableContainerBlockEntity storage(ForgeHost host,Container container) {
        // Check concrete classes before calling a potential mod's inventory methods.
        if (container==null) return null;
        var type=container.getClass();
        if (type!=ChestBlockEntity.class && type!=TrappedChestBlockEntity.class && type!=BarrelBlockEntity.class)
            return null;
        var tile=(RandomizableContainerBlockEntity)container;
        var state=tile.getBlockState();
        if (!host.vanillaBlock(state.getBlock()) || !ForgeHost.vanillaTile(tile,state)) return null;
        if (type==BarrelBlockEntity.class)
            return state.is(Blocks.BARREL) && tile.getType()==BlockEntityType.BARREL ? tile : null;
        boolean trap=type==TrappedChestBlockEntity.class;
        return state.is(trap ? Blocks.TRAPPED_CHEST : Blocks.CHEST) &&
                tile.getType()==(trap ? BlockEntityType.TRAPPED_CHEST : BlockEntityType.CHEST) ? tile : null;
    }

    static boolean supports(AbstractContainerMenu menu) {
        return menu!=null && (menu.getClass()==ChestMenu.class || menu.getClass()==HopperMenu.class ||
                menu.getClass()==DispenserMenu.class);
    }

    // The menu's own container must back every top slot. A hopper minecart uses
    // the same menu, and a dropper shares its menu type with a dispenser.
    private static NativeStorage machine(ForgeHost host,ServerPlayer player,AbstractContainerMenu menu) {
        boolean hopper=menu.getClass()==HopperMenu.class;
        if (!hasType(menu,hopper ? MenuType.HOPPER : MenuType.GENERIC_3x3)) return null;
        var top=hopper ? ((HopperContainer)menu).soil$hopper() : ((DispenserContainer)menu).soil$dispenser();
        if (!(top instanceof RandomizableContainerBlockEntity tile)) return null;
        StorageType type;
        if (hopper && tile.getClass()==HopperBlockEntity.class && tile.getType()==BlockEntityType.HOPPER &&
                tile.getBlockState().is(Blocks.HOPPER)) type=StorageType.HOPPER;
        else if (!hopper && tile.getClass()==DispenserBlockEntity.class && tile.getType()==BlockEntityType.DISPENSER &&
                tile.getBlockState().is(Blocks.DISPENSER)) type=StorageType.DISPENSER;
        else if (!hopper && tile.getClass()==DropperBlockEntity.class && tile.getType()==BlockEntityType.DROPPER &&
                tile.getBlockState().is(Blocks.DROPPER)) type=StorageType.DROPPER;
        else return null;
        var state=tile.getBlockState();
        if (!host.vanillaBlock(state.getBlock()) || !ForgeHost.vanillaTile(tile,state) ||
                !standardSlots(menu,top,player,type.slots)) return null;
        return new NativeStorage(menu,tile,null,type);
    }

    private static boolean hasType(AbstractContainerMenu menu,MenuType<?> type) {
        try { return menu.getType()==type; }
        catch (UnsupportedOperationException noType) { return false; }
    }

    private static NativeStorage identify(ForgeHost host,ServerPlayer player,AbstractContainerMenu candidate) {
        if (!supports(candidate)) return null;
        if (!(candidate instanceof ChestMenu menu)) return machine(host,player,candidate);
        var top=menu.getContainer();
        int size=menu.getRowCount()*9;
        if (top==null || !hasType(menu,size==27 ? MenuType.GENERIC_9x3 : MenuType.GENERIC_9x6)) return null;
        RandomizableContainerBlockEntity first;
        ChestBlockEntity second=null;
        if (size==27) {
            first=storage(host,top);
            if (first==null || first instanceof ChestBlockEntity &&
                    first.getBlockState().getValue(ChestBlock.TYPE)!=ChestType.SINGLE) return null;
        } else if (size==54 && top.getClass()==CompoundContainer.class) {
            var pair=(ChestHalves)top;
            first=storage(host,pair.soil$first());
            var other=storage(host,pair.soil$second());
            if (first==null || !(other instanceof ChestBlockEntity b) || b.getClass()!=first.getClass() ||
                    first.getLevel()!=b.getLevel()) return null;
            var state=first.getBlockState();
            var facing=state.getValue(ChestBlock.FACING);
            var right=state.getValue(ChestBlock.TYPE);
            var left=b.getBlockState().getValue(ChestBlock.TYPE);
            // Removing one half can already have turned the surviving half into a single chest.
            if (facing!=b.getBlockState().getValue(ChestBlock.FACING) ||
                    !first.getBlockPos().relative(facing.getCounterClockWise()).equals(b.getBlockPos()) ||
                    right==ChestType.LEFT || left==ChestType.RIGHT ||
                    right==ChestType.SINGLE && left==ChestType.SINGLE) return null;
            second=b;
        } else return null;
        if (!standardSlots(menu,top,player,size)) return null;
        return new NativeStorage(menu,first,second,first instanceof BarrelBlockEntity ? StorageType.BARREL : StorageType.CHEST);
    }

    private static boolean standardSlots(AbstractContainerMenu menu,Container top,ServerPlayer player,int size) {
        if (top.getContainerSize()!=size || menu.slots.size()!=size+36) return false;
        for (int i=0;i<menu.slots.size();i++) {
            var slot=menu.getSlot(i);
            if (slot==null || slot.getClass()!=Slot.class || slot.index!=i ||
                    slot.container!=(i<size ? top : player.getInventory()) ||
                    slot.getContainerSlot()!=(i<size ? i : (i-size+9)%36)) return false;
        }
        return true;
    }

    static NativeStorage resolve(ForgeHost host,ServerPlayer player,AbstractContainerMenu candidate) {
        var storage=identify(host,player,candidate);
        if (storage==null || !loaded(host,player.serverLevel(),storage.first)) return null;
        if (storage.second!=null && (!loaded(host,player.serverLevel(),storage.second) ||
                storage.first.getBlockState().getValue(ChestBlock.TYPE)!=ChestType.RIGHT ||
                storage.second.getBlockState().getValue(ChestBlock.TYPE)!=ChestType.LEFT)) return null;
        return storage;
    }

    // Closing the previous window can move the player or replace this provider
    // before vanilla constructs its candidate. Leave unrecognized menus alone.
    static boolean invalidCandidate(ForgeHost host,ServerPlayer player,AbstractContainerMenu candidate) {
        var storage=identify(host,player,candidate);
        if (storage==null || !candidate.getCarried().isEmpty() || !(storage.first.getLevel() instanceof ServerLevel) ||
                ((StorageLoot)storage.first).soil$pendingLoot()!=null ||
                storage.second!=null && ((StorageLoot)storage.second).soil$pendingLoot()!=null) return false;
        var level=player.serverLevel();
        return !loadedIdentity(host,level,storage.first) ||
                storage.second!=null && !loadedIdentity(host,level,storage.second);
    }

    static void undoOpen(ForgeHost host,ServerPlayer player,AbstractContainerMenu candidate,boolean wasSpectator) {
        if (wasSpectator || !(candidate instanceof ChestMenu menu) || menu.getClass()!=ChestMenu.class) return;
        var top=menu.getContainer();
        if (menu.getRowCount()==3) undoOpen(host,player,top);
        else if (menu.getRowCount()==6 && top.getClass()==CompoundContainer.class) {
            var pair=(ChestHalves)top;
            var first=pair.soil$first();
            var second=pair.soil$second();
            try { undoOpen(host,player,first); }
            finally { if (second!=first) undoOpen(host,player,second); }
        }
    }

    private static void undoOpen(ForgeHost host,ServerPlayer player,Container container) {
        var tile=storage(host,container);
        if (tile==null || !(tile.getLevel() instanceof ServerLevel level) || !loadedIdentity(host,level,tile)) return;
        // stopOpen checks the player's current mode. Undo the original increment
        // even after a switch to spectator, without recounting unrelated viewers.
        var counter=tile instanceof BarrelBlockEntity ? ((BarrelOpeners)tile).soil$barrelOpeners() :
                ((ChestOpeners)tile).soil$chestOpeners();
        if (counter.getOpenerCount()>0) counter.decrementOpeners(player,level,tile.getBlockPos(),tile.getBlockState());
    }

    static Bridge.Position location(ServerLevel level,RandomizableContainerBlockEntity first,ChestBlockEntity second) {
        var at=first.getBlockPos();
        if (second==null) return ForgeHost.at(level,at);
        var other=second.getBlockPos();
        return new Bridge.Position(ForgeHost.key(level),(at.getX()+other.getX())/2d,at.getY(),
                (at.getZ()+other.getZ())/2d,0,0);
    }

    Bridge.ClosedChest snapshot(ForgeHost host,ServerPlayer player) {
        var location=location(player.serverLevel(),first,second);
        Component title=first.getDisplayName();
        if (second!=null && !first.hasCustomName()) title=second.hasCustomName() ? second.getDisplayName() :
                Component.translatable("container.chestDouble");
        int size=second==null ? type.slots : 54;
        var items=new ArrayList<Bridge.StackData>(size);
        for (int i=0;i<size;i++) items.add(host.stackData(menu.getSlot(i).getItem()));
        return new Bridge.ClosedChest(player.getUUID(),menu.containerId,title.getString(),location,items,type,
                host.stackData(menu.getCarried()));
    }
}

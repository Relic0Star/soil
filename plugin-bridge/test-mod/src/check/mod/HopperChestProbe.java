package check.mod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.wrapper.InvWrapper;

/** Exercise the same cached handler while the east half is absent and after it is rebuilt. */
final class HopperChestProbe {
    private static final BlockPos WEST=new BlockPos(12,74,12),EAST=WEST.east();
    private static final BlockPos UPPER=WEST.above(),LOWER=WEST.below(),POWER=UPPER.east();

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("Unexpected stale chest fixture");
    }

    private static <T extends RandomizableContainerBlockEntity> T owned(ServerLevel level,LevelChunk chunk,
            BlockPos at,BlockState state,Class<T> type,String owner,Item... contents) {
        var tile=chunk.getBlockEntities().get(at);
        require(tile!=null && tile.getClass()==type && !tile.isRemoved() && tile.getLevel()==level &&
                tile.getBlockPos().equals(at) && tile.getBlockState()==state && chunk.getBlockState(at)==state);
        var container=type.cast(tile);
        // Compare serialized contents before any getItem call could unpack a loot table.
        var data=container.saveWithoutMetadata();
        var expected=new CompoundTag();
        expected.putString("Lock",owner);
        if (container instanceof HopperBlockEntity) {
            int cooldown=at.equals(LOWER) ? data.getInt("TransferCooldown") : 0;
            require(cooldown>=0 && cooldown<=8);
            expected.putInt("TransferCooldown",cooldown);
        }
        var slots=NonNullList.withSize(container.getContainerSize(),ItemStack.EMPTY);
        for (int i=0;i<contents.length;i++) if (contents[i]!=null) slots.set(i,new ItemStack(contents[i]));
        require(data.equals(ContainerHelper.saveAllItems(expected,slots)));
        return container;
    }

    private static InvWrapper handler(ChestBlockEntity west,ChestBlockEntity east) {
        var actual=west.getCapability(ForgeCapabilities.ITEM_HANDLER,Direction.UP).resolve().orElseThrow();
        require(actual.getClass()==InvWrapper.class);
        var wrapper=(InvWrapper)actual;
        var slots=wrapper.getInv();
        require(slots.getClass()==CompoundContainer.class && ((CompoundContainer)slots).contains(east) &&
                ((CompoundContainer)slots).contains(west) && slots.getContainerSize()==54 &&
                slots.getItem(27)==west.getItem(0));
        return wrapper;
    }

    private static void push(ServerLevel level,LevelChunk chunk,HopperBlockEntity upper,BlockState enabled,String owner) {
        require(chunk.getBlockState(POWER).is(Blocks.AIR) &&
                owned(level,chunk,UPPER,enabled,HopperBlockEntity.class,owner,Items.DIAMOND)==upper);
        HopperBlockEntity.pushItemsTick(level,UPPER,enabled,upper);
        require(upper.getLastUpdateTime()==level.getGameTime() &&
                owned(level,chunk,UPPER,enabled,HopperBlockEntity.class,owner,Items.DIAMOND)==upper);
    }

    // A mod can call the public pull directly, even on a powered hopper.
    static boolean directPull(ServerLevel level,String owner,boolean nested) {
        var chunk=level.getChunkSource().getChunkNow(0,0);
        require(chunk!=null && chunk.getBlockState(POWER).is(nested ? Blocks.AIR : Blocks.REDSTONE_BLOCK) &&
                chunk.getBlockState(LOWER.east()).is(Blocks.REDSTONE_BLOCK));
        var locked=Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING,Direction.DOWN)
                .setValue(HopperBlock.ENABLED,false);
        var upperState=locked.setValue(HopperBlock.ENABLED,nested);
        var chest=Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING,Direction.NORTH);
        var left=chest.setValue(ChestBlock.TYPE,ChestType.LEFT);
        var right=chest.setValue(ChestBlock.TYPE,ChestType.RIGHT);
        var upper=owned(level,chunk,UPPER,upperState,HopperBlockEntity.class,owner,Items.DIAMOND);
        var lower=owned(level,chunk,LOWER,locked,HopperBlockEntity.class,owner,null,
                Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE);
        var west=owned(level,chunk,WEST,left,ChestBlockEntity.class,owner,Items.EMERALD);
        var east=owned(level,chunk,EAST,right,ChestBlockEntity.class,owner);
        var before=lower.saveWithFullMetadata();
        long lastTick=lower.getLastUpdateTime();
        boolean moved,transferred;
        try {
            moved=HopperBlockEntity.suckInItems(level,lower);
        } finally {
            require(owned(level,chunk,UPPER,upperState,HopperBlockEntity.class,owner,Items.DIAMOND)==upper &&
                    owned(level,chunk,EAST,right,ChestBlockEntity.class,owner)==east);
            transferred=!before.equals(lower.saveWithFullMetadata());
            if (transferred) {
                // Restore only the exact one-item transfer, even if the call failed.
                require(owned(level,chunk,WEST,left,ChestBlockEntity.class,owner)==west &&
                        owned(level,chunk,LOWER,locked,HopperBlockEntity.class,owner,Items.EMERALD,
                                Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE)==lower);
                west.setItem(0,lower.removeItemNoUpdate(0));
                lower.setChanged();
                west.setChanged();
            }
            require(owned(level,chunk,WEST,left,ChestBlockEntity.class,owner,Items.EMERALD)==west &&
                    owned(level,chunk,LOWER,locked,HopperBlockEntity.class,owner,null,
                            Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE)==lower &&
                    before.equals(lower.saveWithFullMetadata()) && lastTick==lower.getLastUpdateTime());
        }
        require(moved==transferred);
        return moved;
    }

    @SuppressWarnings("deprecation")
    static void run(ServerLevel level,String owner) {
        var chunk=level.getChunkSource().getChunkNow(0,0);
        var redstone=Blocks.REDSTONE_BLOCK.defaultBlockState();
        var locked=Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING,Direction.DOWN)
                .setValue(HopperBlock.ENABLED,false);
        var chest=Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING,Direction.NORTH);
        var left=chest.setValue(ChestBlock.TYPE,ChestType.LEFT);
        var right=chest.setValue(ChestBlock.TYPE,ChestType.RIGHT);
        require(chunk!=null && chunk.getBlockState(POWER)==redstone && chunk.getBlockState(LOWER.east())==redstone &&
                chunk.getBlockState(UPPER.above()).is(Blocks.AIR) &&
                level.getEntities((Entity)null,new AABB(UPPER).expandTowards(0,1,0),entity->true).isEmpty());
        var upper=owned(level,chunk,UPPER,locked,HopperBlockEntity.class,owner,Items.DIAMOND);
        var lower=owned(level,chunk,LOWER,locked,HopperBlockEntity.class,owner,null,
                Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE,Items.COBBLESTONE);
        var lowerBefore=lower.saveWithFullMetadata();
        var west=owned(level,chunk,WEST,left,ChestBlockEntity.class,owner,Items.EMERALD);
        var old=owned(level,chunk,EAST,right,ChestBlockEntity.class,owner);
        var capability=west.getCapability(ForgeCapabilities.ITEM_HANDLER,Direction.UP);
        var cached=handler(west,old);
        var empty=old.saveWithoutMetadata();
        var fresh=new ChestBlockEntity(EAST,right);
        var blank=fresh.saveWithoutMetadata();
        fresh.load(empty.copy());
        require(empty.equals(fresh.saveWithoutMetadata()));
        try {
            // Complete neighbour updates before the missing-entity interval. Level.getBlockEntity
            // would create a replacement immediately, so only inspect the loaded chunk's map.
            require(level.setBlockAndUpdate(POWER,Blocks.AIR.defaultBlockState()));
            var enabled=locked.setValue(HopperBlock.ENABLED,true);
            require(owned(level,chunk,EAST,right,ChestBlockEntity.class,owner)==old &&
                    owned(level,chunk,WEST,left,ChestBlockEntity.class,owner,Items.EMERALD)==west &&
                    handler(west,old)==cached);
            try {
                chunk.removeBlockEntity(EAST);
                require(old.isRemoved() && !chunk.getBlockEntities().containsKey(EAST) &&
                        west.getCapability(ForgeCapabilities.ITEM_HANDLER,Direction.UP)==capability &&
                        capability.resolve().orElseThrow()==cached);
                push(level,chunk,upper,enabled,owner);
                require(!chunk.getBlockEntities().containsKey(EAST) && empty.equals(old.saveWithoutMetadata()) &&
                        owned(level,chunk,WEST,left,ChestBlockEntity.class,owner,Items.EMERALD)==west);
            } finally {
                var current=chunk.getBlockEntities().get(EAST);
                if (current!=old) {
                    // A failing implementation might have materialized an empty default
                    // chest. Never overwrite a different block or any unrecognized contents.
                    require(chunk.getBlockState(EAST)==right && (current==null ||
                            current.getClass()==ChestBlockEntity.class && current.getLevel()==level &&
                            current.getBlockPos().equals(EAST) && current.getBlockState()==right &&
                            blank.equals(current.saveWithoutMetadata())));
                    level.setBlockEntity(fresh);
                    require(owned(level,chunk,EAST,right,ChestBlockEntity.class,owner)==fresh);
                }
            }
            require(chunk.getBlockEntities().get(EAST)==fresh && handler(west,old)==cached);
            push(level,chunk,upper,enabled,owner);
            require(empty.equals(old.saveWithoutMetadata()) && empty.equals(fresh.saveWithoutMetadata()));
        } finally {
            try {
                if (chunk.getBlockState(POWER).is(Blocks.AIR)) require(level.setBlockAndUpdate(POWER,redstone));
                require(chunk.getBlockState(POWER)==redstone && chunk.getBlockState(UPPER)==locked);
            } finally {
                if (chunk.getBlockEntities().get(WEST)==west && west.getBlockState()==left) {
                    // Forge invalidates this half's cached handler even for the same state.
                    west.setBlockState(left);
                }
            }
        }
        require(chunk.getBlockState(LOWER.east())==redstone && chunk.getBlockState(LOWER)==locked &&
                chunk.getBlockEntities().get(LOWER)==lower && !lower.isRemoved() && lower.getLevel()==level &&
                lower.getBlockState()==locked && lowerBefore.equals(lower.saveWithFullMetadata()) &&
                owned(level,chunk,UPPER,locked,HopperBlockEntity.class,owner,Items.DIAMOND)==upper &&
                owned(level,chunk,WEST,left,ChestBlockEntity.class,owner,Items.EMERALD)==west &&
                owned(level,chunk,EAST,right,ChestBlockEntity.class,owner)==fresh &&
                empty.equals(old.saveWithoutMetadata()) && handler(west,fresh)!=cached);
    }
}

package dev.regionforge.runtime;

import dev.regionforge.mixin.LootAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.registries.ForgeRegistries;
import java.util.ArrayList;
import java.util.List;

/**
 * Both potential inventory targets have to be known before a hopper may
 * leave the level thread. A barrel is one container, never a joined chest.
 * Every target lies within one block of its ticker, inside the region halo.
 * Neither absent-container entity searches nor loot table creation qualify.
 */
record HopperTransfer(HopperBlockEntity hopper, BlockState state, BarrelBlockEntity from, BarrelBlockEntity to,
                      List<Runnable> changes) {
    static HopperTransfer capture(ServerLevel level, HopperBlockEntity hopper) {
        var state = hopper.getBlockState();
        if (!state.is(Blocks.HOPPER) || !state.getValue(HopperBlock.ENABLED) || !ordinary(hopper)) return null;
        var pos = hopper.getBlockPos();
        var from = barrel(level, pos.above());
        if (from == null) return null;
        var to = barrel(level, pos.relative(state.getValue(HopperBlock.FACING)));
        if (to == null || to == from) return null;
        return new HopperTransfer(hopper,state,from,to,new ArrayList<>());
    }

    private static BarrelBlockEntity barrel(ServerLevel level, BlockPos pos) {
        // Do not change ticketing or activate a pending loot table to plan a job.
        if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null
                || !level.getBlockState(pos).is(Blocks.BARREL)) return null;
        var be = level.getBlockEntity(pos);
        if (be == null || be.getClass() != BarrelBlockEntity.class || be.getLevel() != level) return null;
        var barrel = (BarrelBlockEntity) be;
        return closed(barrel) && ordinary(barrel) ? barrel : null;
    }

    private static boolean closed(BarrelBlockEntity barrel) {
        var state = barrel.getBlockState();
        return state.is(Blocks.BARREL) && !state.getValue(BarrelBlock.OPEN);
    }

    private static boolean ready(RandomizableContainerBlockEntity container) {
        return !container.isRemoved() && ((LootAccess) container).regionforge$lootTable() == null;
    }

    private static boolean ordinary(RandomizableContainerBlockEntity container) {
        if (!ready(container)) return false;
        for (int i=0; i<container.getContainerSize(); i++) {
            var item = container.getItem(i);
            if (item.isEmpty()) continue;
            var key = ForgeRegistries.ITEMS.getKey(item.getItem());
            if (key == null || !key.getNamespace().equals("minecraft") || item.hasTag()) return false;
        }
        return true;
    }

    boolean current() {
        return hopper.getBlockState() == state && ready(hopper) && ready(from) && ready(to) && closed(from) && closed(to);
    }

    BlockEntity lookup(BlockPos pos) {
        if (pos.equals(from.getBlockPos()) && ready(from)) return from;
        if (pos.equals(to.getBlockPos()) && ready(to)) return to;
        return null;
    }

    // updateNeighbourForOutputSignal examines the adjacent block, then
    // possibly one block farther through a conductor. Only these inert
    // vanilla neighbours are safe to notify at the end of this batch.
    // In particular a comparator, wire, mod block or unknown chunk forces
    // a synchronous call with the exact live inventory at that point.
    private static boolean inert(Block block) {
        return block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR
                || block == Blocks.STONE || block == Blocks.HOPPER || block == Blocks.BARREL;
    }

    boolean buffer(ServerLevel level, BlockPos pos, Runnable change) {
        if (!pos.equals(hopper.getBlockPos()) && lookup(pos) == null) return false;
        for (var direction : Direction.values()) {
            var next = pos.relative(direction);
            if (level.getChunkSource().getChunkNow(next.getX() >> 4, next.getZ() >> 4) == null) return false;
            var state = level.getBlockState(next);
            if (!inert(state.getBlock())) return false;
            if (!state.isAir()) {
                var beyond = next.relative(direction);
                if (level.getChunkSource().getChunkNow(beyond.getX() >> 4, beyond.getZ() >> 4) == null
                        || !inert(level.getBlockState(beyond).getBlock())) return false;
            }
        }
        changes.add(change);
        return true;
    }

    void notifyOwner() { changes.forEach(Runnable::run); }
}

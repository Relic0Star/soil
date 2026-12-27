package dev.regionforge.runtime;

import dev.regionforge.core.RegionPlan;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * The level thread still selects positions through vanilla's randValue LCG.
 * Defer only contiguous runs of selected, bounded vegetation callbacks. Fluid
 * random ticks and other block families flush the run before their callbacks.
 * Finish before custom spawners and the chunk change broadcast.
 */
public final class RandomTicks {
    public interface Access {
        RandomTicks regionforge$randomTicks();
    }

    private record Pick(BlockPos pos, Block block) {}
    private final Engine engine;
    private final ServerLevel level;
    private final int size;
    private final List<Pick> selected = new ArrayList<>();
    private LivePhase phase;
    private int batches, groups;
    private boolean flushing;

    public RandomTicks(Engine engine, ServerLevel level) {
        this.engine = engine;
        this.level = level;
        size = Math.max(4, engine.settings.cellChunks());
    }

    public static RandomTicks current(ServerLevel level) {
        return ((Access) level.getChunkSource()).regionforge$randomTicks();
    }

    public boolean select(BlockState state, BlockPos pos) {
        if (flushing) return false;
        Block block = state.getBlock();
        if (block != Blocks.GRASS_BLOCK && block != Blocks.MYCELIUM && block != Blocks.FARMLAND
                && block != Blocks.WHEAT && block != Blocks.CARROTS && block != Blocks.POTATOES
                && block != Blocks.BEETROOTS && block != Blocks.NETHER_WART) {
            flush();
            return false;
        }
        selected.add(new Pick(pos.immutable(), block));
        if (selected.size() == 65536) flush();
        return true;
    }

    private void tick(Pick pick) {
        // Re-read: vanilla can sample a position twice in one tick. Never
        // advance a crop from an earlier age or resurrect converted soil.
        var state = level.getBlockState(pick.pos);
        if (state.getBlock() != pick.block || !state.isRandomlyTicking()) return;
        var scope = LivePhase.scope();
        if (scope != null) {
            if (pick.block == Blocks.GRASS_BLOCK || pick.block == Blocks.MYCELIUM) scope.recordGrass();
            else if (pick.block == Blocks.FARMLAND) scope.recordSoil();
            else scope.recordCrop();
        }
        state.randomTick(level, pick.pos, level.random);
    }

    public void flush() {
        if (selected.isEmpty() || flushing) return;
        flushing = true;
        try {
            if (selected.size() < engine.settings.minRandomTicks()) {
                selected.forEach(this::tick);
                return;
            }
            var plan = new RegionPlan<Pick>(size);
            for (var pick : selected) {
                var pos = pick.pos;
                plan.add(pos.getX() >> 4, pos.getZ() >> 4, pick.block == Blocks.FARMLAND ? 4 : 1, pick);
            }
            var lanes = plan.seal();
            if (lanes.size() < 2) {
                selected.forEach(this::tick);
                return;
            }
            if (phase == null) phase = new LivePhase(engine, level, "vegetation", size);
            phase.run(lanes, this::tick);
            batches++;
            groups += lanes.size();
        } finally {
            selected.clear();
            flushing = false;
        }
    }

    public void finish() {
        flush();
        if (phase != null) engine.recordRandom(phase, batches, groups);
    }
}

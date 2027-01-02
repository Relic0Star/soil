package dev.regionforge.runtime;

import dev.regionforge.core.RegionPlan;
import dev.regionforge.core.TickIndex;
import dev.regionforge.mixin.LevelOwnerAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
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
    public interface Indexed {
        long regionforge$advance(TickIndex index,int seed,int speed);
    }
    public interface Access {
        RandomTicks regionforge$randomTicks();
    }

    private record Pick(BlockPos pos, Block block) {}
    private final Engine engine;
    private final TickIndex index;
    private final ServerLevel level;
    private final int size;
    private final List<Pick> selected = new ArrayList<>();
    private LivePhase phase;
    private int batches, groups;
    private boolean flushing;

    public RandomTicks(Engine engine, ServerLevel level) {
        this.engine = engine;
        this.level = level;
        index = engine.tickIndex.ownerEnabled() ? engine.tickIndex : null;
        size = Math.max(4, engine.settings.cellChunks());
    }

    public static RandomTicks current(ServerLevel level) {
        return ((Access) level.getChunkSource()).regionforge$randomTicks();
    }

    public boolean indexed() { return index!=null && index.ownerEnabled(); }

    public static boolean active(BlockState state) {
        return state.isRandomlyTicking() || state.getFluidState().isRandomlyTicking();
    }

    // Only fast-forward when an entire section iteration is inert.
    // A single possible callback keeps the original loop, including the
    // normal block/fluid order and any calls the callbacks make to the LCG.
    public boolean skip(LevelChunkSection section,int speed) {
        var states=section.getStates();
        if (speed<=0 || speed>512 || states.getClass()!=PalettedContainer.class
                || !((Object)states instanceof Indexed access)) return false;
        var owner=(LevelOwnerAccess)(Object)level;
        int seed=owner.regionforge$getTickState();
        long end=access.regionforge$advance(index,seed,speed);
        if (end<0) { index.miss();return false; }
        if (index.verifyHit() && !verify(owner,section,speed,seed,(int)end)) {
            index.mismatch();
            dev.regionforge.RegionForge.LOG.error("Random tick index mismatch, disabled for this server run");
            return false;
        }
        owner.regionforge$setTickState((int)end);
        return true;
    }

    // Sample against the actual native selector, independently of the
    // packed formula. Restore the entry state before either outcome.
    private boolean verify(LevelOwnerAccess owner,LevelChunkSection section,int speed,int seed,int expected) {
        try {
            for(int i=0;i<speed;i++) {
                var pos=level.getBlockRandomPos(0,0,0,15);
                if (active(section.getBlockState(pos.getX(),pos.getY(),pos.getZ()))) return false;
            }
            return owner.regionforge$getTickState()==expected;
        } finally {
            owner.regionforge$setTickState(seed);
        }
    }

    public void beforeFluid() {
        if (index!=null) index.fluid();
        flush();
    }

    public boolean select(BlockState state, BlockPos pos) {
        if (index!=null) index.block();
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
        OperationHooks.random(level, state);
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

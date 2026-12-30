package dev.regionforgeprobe;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraftforge.fluids.FluidType;

/** Run the real evaluator on a tiny view containing the registered probe liquid.
 * Each pen samples at most once per execution mode, outside the overlap timer. */
final class PathProbe {
    private final Thread owner = Thread.currentThread();
    private final BlockState liquid;
    private final Set<Integer> samples = ConcurrentHashMap.newKeySet();
    private final AtomicInteger regional = new AtomicInteger(), cases = new AtomicInteger(), callbacks = new AtomicInteger();
    private final AtomicInteger wrongOwner = new AtomicInteger(), mismatches = new AtomicInteger();

    PathProbe(BlockState liquid) { this.liquid = liquid; }

    private enum Trial {
        BLOCK("b", BlockPathTypes.COCOA),
        FLUID_FIRST("bf", BlockPathTypes.DANGER_OTHER),
        FLUID_SECOND("bfpt", BlockPathTypes.STICKY_HONEY),
        NEXT_BLOCK("n", BlockPathTypes.DANGER_FIRE),
        NEXT_FLUID("na", BlockPathTypes.WATER_BORDER),
        NEUTRAL("na", BlockPathTypes.WALKABLE);

        final String order;
        final BlockPathTypes expected;
        Trial(String order, BlockPathTypes expected) { this.order = order; this.expected = expected; }
        boolean adjacent() { return order.startsWith("n"); }
    }

    private final class Query implements BlockGetter {
        final Trial trial;
        final BlockPos origin = new BlockPos(11, 70, -23);
        final BlockPos.MutableBlockPos cursor = origin.mutable();
        final BlockPos sample;
        final StringBuilder order = new StringBuilder();

        Query(Trial trial) {
            this.trial = trial;
            sample = trial.adjacent() ? origin.offset(-1, -1, -1) : origin;
        }

        void hit(char stage, BlockPos pos, Mob mob, BlockPathTypes incoming) {
            callbacks.incrementAndGet();
            if (Thread.currentThread() != owner) wrongOwner.incrementAndGet();
            if (mob != null || pos != cursor || !pos.equals(sample)
                    || incoming != (trial.adjacent() ? BlockPathTypes.WALKABLE : null)) mismatches.incrementAndGet();
            order.append(stage);
        }

        void run() {
            var result = trial.adjacent()
                    ? WalkNodeEvaluator.checkNeighbourBlocks(this, cursor, BlockPathTypes.WALKABLE)
                    : WalkNodeEvaluator.getBlockPathTypeStatic(this, cursor);
            var stop = trial == Trial.NEUTRAL ? origin.offset(1, 1, 1) : sample;
            if (result != trial.expected || !cursor.equals(stop) || !trial.order.contentEquals(order)) mismatches.incrementAndGet();
            cases.incrementAndGet();
        }

        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) { return pos.equals(sample) ? liquid : Blocks.AIR.defaultBlockState(); }
        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public int getHeight() { return 256; }
        @Override public int getMinBuildHeight() { return 0; }
    }

    static final class ProbeBlock extends LiquidBlock {
        ProbeBlock(Supplier<? extends FlowingFluid> source) {
            super(source, BlockBehaviour.Properties.copy(Blocks.WATER));
        }

        @Override public BlockPathTypes getBlockPathType(BlockState state, BlockGetter world, BlockPos pos, Mob mob) {
            if (!(world instanceof Query q)) return super.getBlockPathType(state, world, pos, mob);
            q.hit('b', pos, mob, null);
            return q.trial == Trial.BLOCK ? BlockPathTypes.COCOA : null;
        }

        @Override public boolean isPathfindable(BlockState state, BlockGetter world, BlockPos pos, PathComputationType path) {
            if (!(world instanceof Query q)) return super.isPathfindable(state, world, pos, path);
            q.hit(path == PathComputationType.LAND ? 'p' : '?', pos, null, null);
            return true;
        }

        @Override public BlockPathTypes getAdjacentBlockPathType(BlockState state, BlockGetter world, BlockPos pos,
                                                                 Mob mob, BlockPathTypes incoming) {
            if (!(world instanceof Query q)) return super.getAdjacentBlockPathType(state, world, pos, mob, incoming);
            q.hit('n', pos, mob, incoming);
            return q.trial == Trial.NEXT_BLOCK ? BlockPathTypes.DANGER_FIRE : null;
        }
    }

    static class ProbeType extends FluidType {
        ProbeType(Properties properties) { super(properties); }

        @Override public BlockPathTypes getBlockPathType(FluidState state, BlockGetter world, BlockPos pos, Mob mob, boolean passable) {
            if (!(world instanceof Query q)) return super.getBlockPathType(state, world, pos, mob, passable);
            q.hit(passable ? 't' : 'f', pos, mob, null);
            if (passable) return BlockPathTypes.STICKY_HONEY;
            return q.trial == Trial.FLUID_FIRST ? BlockPathTypes.DANGER_OTHER : null;
        }

        @Override public BlockPathTypes getAdjacentBlockPathType(FluidState state, BlockGetter world, BlockPos pos,
                                                                 Mob mob, BlockPathTypes incoming) {
            if (!(world instanceof Query q)) return super.getAdjacentBlockPathType(state, world, pos, mob, incoming);
            q.hit('a', pos, mob, incoming);
            return q.trial == Trial.NEXT_FLUID ? BlockPathTypes.WATER_BORDER : null;
        }
    }

    void sample(int pen) {
        boolean worker = Thread.currentThread() != owner;
        if (!samples.add(worker ? pen + 4 : pen)) return;
        if (worker) regional.incrementAndGet();
        for (var trial : Trial.values()) new Query(trial).run();
    }

    String report() {
        return " pathSamples=" + samples.size() + " pathRegional=" + regional + " pathCases=" + cases
                + " pathCallbacks=" + callbacks + " pathWrongOwner=" + wrongOwner + " pathMismatches=" + mismatches;
    }
}

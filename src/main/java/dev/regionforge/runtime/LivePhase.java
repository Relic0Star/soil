package dev.regionforge.runtime;

import dev.regionforge.core.*;
import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.mixin.LevelOwnerAccess;
import dev.regionforge.mixin.EntityStateAccess;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.fluids.FluidType;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/** Shared lifetime of a single live-world phase. Scope is installed only
 * for a worker holding the owner's read lease. World effects run exclusively
 * on the calling level thread. That thread cannot advance until all leases end. */
public final class LivePhase {
    // The barrier creates workers with a local lease slot. Its inline and
    // overflow jobs on the coordinator use OwnerGate's local branch.
    private static final WorkerScope<Scope> CURRENT = new WorkerScope<>();
    private final Engine engine;
    private final ServerLevel level;
    private final String name;
    private final int cellSize;
    private final OwnerGate gate;
    private final AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();
    private final LongAdder animals = new LongAdder(), items = new LongAdder();
    private final LongAdder falling = new LongAdder(), orbs = new LongAdder();
    private final LongAdder ownerActors = new LongAdder();
    private final LongAdder villagers = new LongAdder(), poiCalls = new LongAdder();
    private final LongAdder retryDraws = new LongAdder();
    private final LongAdder distanceHits = new LongAdder();
    private final LongAdder settledReads = new LongAdder(), pendingReads = new LongAdder();
    private final LongAdder blocks = new LongAdder(), fluids = new LongAdder();
    private final LongAdder circuits = new LongAdder();
    private final LongAdder hoppers = new LongAdder(), transfers = new LongAdder();
    private final LongAdder deferredChanges = new LongAdder();
    private final LongAdder crops = new LongAdder(), soil = new LongAdder(), grass = new LongAdder();
    private long batches;

    LivePhase(Engine engine, ServerLevel level, String name, int cellSize) {
        this.engine = engine;
        this.gate = new OwnerGate(engine.settings.ownerBatching());
        this.level = level;
        this.name = name;
        this.cellSize = cellSize;
    }

    int peak() { return peak.get(); }
    long handoffs() { return gate.handoffs(); }
    long ownerRounds() { return gate.rounds(); }
    int ownerBatchPeak() { return gate.peakBatch(); }
    long animals() { return animals.sum(); }
    long falling() { return falling.sum(); }
    long orbs() { return orbs.sum(); }
    long ownerActors() { return ownerActors.sum(); }
    long villagers() { return villagers.sum(); }
    long poiCalls() { return poiCalls.sum(); }
    long retryDraws() { return retryDraws.sum(); }
    long distanceHits() { return distanceHits.sum(); }
    long settledReads() { return settledReads.sum(); }
    long pendingReads() { return pendingReads.sum(); }
    long items() { return items.sum(); }
    long blocks() { return blocks.sum(); }
    long fluids() { return fluids.sum(); }
    long circuits() { return circuits.sum(); }
    long hoppers() { return hoppers.sum(); }
    long transfers() { return transfers.sum(); }
    long deferredChanges() { return deferredChanges.sum(); }
    long crops() { return crops.sum(); }
    long soil() { return soil.sum(); }
    long grass() { return grass.sum(); }

    public static Scope scope() {
        return CURRENT.current();
    }

    // Both Entity.baseTick and ItemEntity.tick invoke the Forge fluid scan.
    // Hand off the complete scan, including currents and the fall/extinguish
    // reductions, once. Replaying the scan after a mod callback would apply
    // movement twice. An ordinary Forge-only world needs no extra reads.
    public static boolean tickFluids(Entity entity) {
        var access = (EntityStateAccess) entity;
        var scope = scope();
        if (scope == null || scope.localFluids(entity)) return access.regionforge$fluidTick();
        return scope.call(FLUID_SCAN, access::regionforge$fluidTick);
    }

    public static boolean fluidPredicate(Entity entity, BiPredicate<FluidType, Double> predicate) {
        var scope = scope();
        // The zero-argument final method only checks Forge's map size.
        // Even an empty map still goes through the original predicate method.
        if (scope == null || !entity.isInFluidType()) return entity.isInFluidType(predicate);
        scope.check(entity.level());
        return scope.call(FLUID_PREDICATE, () -> entity.isInFluidType(predicate));
    }

    public static FluidType fluidType(Entity entity, FluidState state) {
        var scope = scope();
        if (scope == null || state == Fluids.EMPTY.defaultFluidState()) return state.getFluidType();
        scope.check(entity.level());
        return scope.call(FLUID_TYPE, state, state::getFluidType);
    }

    public static float friction(BlockState state, LevelReader world, BlockPos pos, Entity entity) {
        var scope = scope();
        if (scope == null) return state.getFriction(world, pos, entity);
        scope.check(entity.level());
        if (scope.stockState(state)) return state.getFriction(world, pos, entity);
        return scope.call(ENTITY_FRICTION, state, () -> state.getFriction(world, pos, entity));
    }

    public final class Scope {
        public boolean stockModSet() { return engine.stockModSet; }
        public boolean stockState(BlockState state) {
            return state.getClass() == BlockState.class && stockBlock(state.getBlock());
        }
        public boolean stockBlock(Block block) {
            if (engine.stockModSet) return true;
            if (block.getClass().getModule() != Block.class.getModule()) return false;
            var key = ForgeRegistries.BLOCKS.getKey(block);
            return key != null && key.getNamespace().equals("minecraft") && ForgeRegistries.BLOCKS.getValue(key) == block;
        }
        private boolean localFluids(Entity entity) {
            check(entity.level());
            if (engine.stockModSet) return true;
            // A superset of Forge's deflated box. Never ask a custom fluid
            // whether it is air on a worker. Uncertain bounds go to the owner.
            var box = entity.getBoundingBox();
            int x0 = Mth.floor(box.minX), x1 = Mth.ceil(box.maxX);
            int y0 = Mth.floor(box.minY), y1 = Mth.ceil(box.maxY);
            int z0 = Mth.floor(box.minZ), z1 = Mth.ceil(box.maxZ);
            if (!DryVolume.small(x0,x1,y0,y1,z0,z1) || level.getClass() != ServerLevel.class
                    || level.isDebug() || level.isOutsideBuildHeight(y0) || level.isOutsideBuildHeight(y1-1)
                    || !(level.getChunkForCollisions(x0>>4,z0>>4) instanceof LevelChunk chunk)
                    || chunk.getClass() != LevelChunk.class || chunk.getLevel() != level) return false;
            var empty = Fluids.EMPTY.defaultFluidState();
            for (int y = y0; y < y1; y++) {
                var section = chunk.getSection(level.getSectionIndex(y));
                if (section.getClass() != LevelChunkSection.class) return false;
                for (int x = x0; x < x1; x++) for (int z = z0; z < z1; z++)
                    if (section.getFluidState(x&15, y&15, z&15) != empty) return false;
            }
            return true;
        }

        private final RandomSource random;
        private final HandoffTrace.Lane trace;
        private final OperationAudit.Window audit = engine.operations.current();
        private final ReadLease<LevelChunk> chunks = new ReadLease<>(gate, engine.settings.leaseChunkCache());
        private HopperTransfer route;
        private Map<Long,Integer> distances;
        private long distanceVersion;

        private Scope(long seed, HandoffTrace.Lane trace) {
            this.random = RandomSource.create(seed);
            this.trace = trace;
        }
        public void record(Entity entity) {
            if (entity instanceof ItemEntity) items.increment();
            else if (entity instanceof Animal) animals.increment();
            else if (entity instanceof ExperienceOrb) orbs.increment();
            else if (entity instanceof FallingBlockEntity) falling.increment();
            else if (entity instanceof Villager) villagers.increment();
        }
        public void recordFluid() { fluids.increment(); }
        public void recordBlock() { blocks.increment(); }
        public void recordCircuit() { circuits.increment(); }
        public void recordHopper() { hoppers.increment(); }
        public void recordTransfer() { transfers.increment(); }
        public BlockEntity container(BlockPos pos) { return route == null ? null : route.lookup(pos); }
        public void containerChanged(BlockPos pos, Runnable effect) {
            if (route != null && route.buffer(level, pos, effect)) deferredChanges.increment();
            else perform(CONTAINER_CHANGED, effect);
        }
        void transfer(HopperTransfer checked, TickingBlockEntity ticker) {
            route = checked;
            try { ticker.tick(); }
            finally { route = null; }
        }
        void recordCrop() { crops.increment(); }
        void recordSoil() { soil.increment(); }
        void recordGrass() { grass.increment(); }
        public boolean deferMerge(ItemEntity item) { return engine.merges.request(level, item); }
        public int retryDelay(int bound) {
            retryDraws.increment();
            return random.nextInt(bound);
        }
        public void checkPoi(PoiManager manager) {
            if (level.getPoiManager() != manager) throw new IllegalStateException("Cross-dimension POI access");
            poiCalls.increment();
        }
        public int distance(PoiManager manager, SectionPos pos, long version, VillageDistances graph) {
            if (level.getPoiManager() != manager) throw new IllegalStateException("Cross-dimension POI distance");
            // No value is kept across live phases. A graph with outstanding
            // updates always drains through the original owner-only path.
            if (graph != null && engine.settings.settledPoiReads()) {
                int result = graph.regionforge$readSettled(pos.asLong());
                if (result != VillageDistances.PENDING) {
                    settledReads.increment();
                    return result;
                }
                pendingReads.increment();
                poiCalls.increment();
                return call(POI_PENDING, () -> manager.sectionsToVillage(pos));
            }
            if (distances == null) distances = new HashMap<>();
            if (distanceVersion != version) {
                distances.clear();
                distanceVersion = version;
            }
            long key = pos.asLong();
            Integer cached = distances.get(key);
            if (cached != null) {
                distanceHits.increment();
                return cached;
            }
            poiCalls.increment();
            int value = call(POI_DISTANCE, () -> manager.sectionsToVillage(pos));
            // Retain the version from before the handoff. If another request
            // changed the inputs while we waited, the next read clears this.
            if (distances.size() < 256) distances.put(key, value);
            return value;
        }
        public boolean owns(Level world) { return level == world; }
        public void check(Level world) {
            if (level != world) throw new IllegalStateException("Cross-dimension access during a regional world tick");
        }
        public LevelChunk cachedChunk(long key) { return chunks.lookup(key); }
        public LevelChunk rememberChunk(long key, LevelChunk chunk) { return chunks.remember(key, chunk); }
        public <T> T call(Supplier<T> job) { return call(OTHER, job); }
        public void perform(Runnable job) { perform(OTHER, job); }
        public void ownerActor(Runnable job) { ownerActor(ENTITY_TICK, job); }
        public <T> T call(HandoffOperation operation, Supplier<T> job) {
            return call(operation, null, job);
        }
        public <T> T call(HandoffOperation operation, Object subject, Supplier<T> job) {
            if (audit == null) return submit(operation, job);
            String id = OperationHooks.subject(subject);
            long started = System.nanoTime();
            boolean success = false;
            try {
                T result = submit(operation, job);
                success = true;
                return result;
            } finally {
                var feature = switch (name) {
                    case "entities" -> Compatibility.Feature.ENTITIES;
                    case "hoppers" -> Compatibility.Feature.HOPPERS;
                    case "vegetation" -> Compatibility.Feature.RANDOM;
                    default -> Compatibility.Feature.SCHEDULED;
                };
                audit.handoff(feature, operation, id, System.nanoTime()-started, success);
            }
        }
        private <T> T submit(HandoffOperation operation, Supplier<T> job) {
            return trace == null ? chunks.call(job) : trace.call(chunks, operation, job);
        }
        public void perform(HandoffOperation operation, Runnable job) {
            call(operation, () -> { job.run(); return null; });
        }
        public void ownerActor(HandoffOperation operation, Runnable job) {
            ownerActors.increment();
            perform(operation, job);
        }
    }

    <T> void run(List<RegionPlan.Group<T>> lanes, Consumer<T> visitor) {
        var access = (LevelOwnerAccess) level;
        var random = level.random;
        var dimension = level.dimension().location().toString();
        long seed = level.getSeed() ^ (level.getGameTime() * 0x9e3779b97f4a7c15L) ^ batches
                ^ ((long) dimension.hashCode() << 32) ^ name.hashCode();
        access.regionforge$setRandom(new ScopedRandom(random));
        try {
            gate.run(engine.regions, lanes, group -> {
                long key = RegionPlan.pack(group.cellX(), group.cellZ());
                var scope = new Scope(seed ^ Long.rotateLeft(key * 0xd6e8feb86659fd93L, 21),
                        engine.handoffs.lane(dimension, name, cellSize, group.cellX(), group.cellZ()));
                long begin = System.nanoTime();
                int readers = active.incrementAndGet();
                try {
                    peak.accumulateAndGet(readers, Math::max);
                    CURRENT.run(scope, () -> scope.chunks.readAll(group.items(), visitor));
                } finally {
                    active.decrementAndGet();
                    engine.recordChunkLookups(scope.chunks.hits(), scope.chunks.misses());
                    engine.activity.record(dimension, name, cellSize, group.cellX(), group.cellZ(),
                            group.items().size(), System.nanoTime() - begin);
                }
            }, group -> group.items().forEach(visitor));
        } finally {
            access.regionforge$setRandom(random);
        }
        batches++;
    }

    /** Direct reads of Level.random and getRandom() must never share a
     * LegacyRandomSource across workers. The owner keeps its original stream. */
    private record ScopedRandom(RandomSource original) implements RandomSource {
        private RandomSource source() {
            Scope s = CURRENT.current();
            return s == null ? original : s.random;
        }
        public RandomSource fork() { return source().fork(); }
        public PositionalRandomFactory forkPositional() { return source().forkPositional(); }
        public void setSeed(long seed) { source().setSeed(seed); }
        public int nextInt() { return source().nextInt(); }
        public int nextInt(int bound) { return source().nextInt(bound); }
        public long nextLong() { return source().nextLong(); }
        public boolean nextBoolean() { return source().nextBoolean(); }
        public float nextFloat() { return source().nextFloat(); }
        public double nextDouble() { return source().nextDouble(); }
        public double nextGaussian() { return source().nextGaussian(); }
    }
}

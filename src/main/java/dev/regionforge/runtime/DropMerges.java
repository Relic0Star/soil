package dev.regionforge.runtime;

import dev.regionforge.RegionForge;
import dev.regionforge.api.RegionTask;
import dev.regionforge.core.*;
import dev.regionforge.mixin.ItemMergeAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import java.util.*;

/**
 * Coalesce vanilla stationary-item scans by cell. At the next boundary the
 * owner captures one neighbourhood instead of doing one query per drop.
 * Only detached boxes are searched independently. A later boundary checks
 * identity, location, tickability and current distance before vanilla makes
 * the final stack, tag, target and Forge capability checks.
 */
public final class DropMerges {
    private static final int LIMIT = 8192;
    private final Engine engine;
    private final MinecraftServer server;
    private final int size;
    private final Map<UUID, Request> pending = new HashMap<>();
    private final List<Request> incoming = new ArrayList<>();
    private long scans, searches, pairs, merged, stale, fallback, moved, epoch;
    private record Cell(ResourceKey<Level> dimension, int x, int z) {}
    private record Request(UUID id, Cell cell, int x, int z) {}

    DropMerges(Engine engine, MinecraftServer server) {
        this.engine = engine;
        this.server = server;
        size = engine.settings.cellChunks();
    }

    public boolean enabled() {
        return engine.settings.itemMerges() && engine.clockPolicy() && engine.entityPolicy();
    }

    public boolean request(ServerLevel level, ItemEntity entity) {
        if (!enabled() || entity.getClass() != ItemEntity.class || !stationary(entity)) return false;
        var pos = entity.chunkPosition();
        var id = entity.getUUID();
        synchronized (pending) {
            if (pending.containsKey(id)) return true;
            if (pending.size() >= LIMIT) return false;
            var cell = new Cell(level.dimension(), Math.floorDiv(pos.x, size), Math.floorDiv(pos.z, size));
            var request = new Request(id, cell, pos.x, pos.z);
            pending.put(id, request);
            incoming.add(request);
        }
        return true;
    }

    void invalidate() {
        epoch++;
        synchronized (pending) { pending.clear(); incoming.clear(); }
    }

    void drain() {
        Map<Cell, List<Request>> cells = new LinkedHashMap<>();
        synchronized (pending) {
            if (incoming.isEmpty()) return;
            for (var request : incoming) cells.computeIfAbsent(request.cell, ignored -> new ArrayList<>()).add(request);
            incoming.clear();
        }
        for (var cell : cells.entrySet()) {
            var batch = new Batch(cell.getKey(), cell.getValue(), epoch);
            if (batch.requests.size() < engine.settings.minMergeItems()) {
                // A small cell cannot be promoted to a detached search. Run
                // the original scan now, without consuming a clock ticket.
                try { batch.capture(); }
                finally { release(batch); }
                continue;
            }
            var task = engine.clocks.submit(batch, 1);
            task.result().whenComplete((outcome, failure) -> {
                release(batch);
                if (failure != null) RegionForge.LOG.error("Detached item search failed. Items retained.", failure);
                if (outcome != RegionTask.Outcome.COMMITTED && !batch.inline) stale += batch.requests.size();
            });
        }
    }

    private void release(Batch batch) {
        synchronized (pending) {
            for (var r : batch.requests) if (pending.get(r.id) == r) pending.remove(r.id);
        }
    }

    private static boolean stationary(ItemEntity item) {
        return item.onGround() && item.getDeltaMovement().horizontalDistanceSqr() < 0.00001;
    }

    private static boolean mergeable(ItemEntity item) {
        return item.getClass() == ItemEntity.class && ((ItemMergeAccess) item).regionforge$canMerge();
    }

    private final class Batch implements RegionMailbox.Work<ResourceKey<Level>> {
        final Cell cell;
        final List<Request> requests;
        final long version;
        private ServerLevel level;
        private long captured;
        private List<ItemEntity> entities;
        private long[] chunks;
        private boolean inline;
        private DropGrid.Input input;
        private DropGrid.Result output;

        Batch(Cell cell, List<Request> requests, long version) {
            this.cell = cell;
            this.requests = requests;
            this.version = version;
        }

        private boolean valid(ItemEntity item) {
            return item.level() == level && mergeable(item) && level.getEntity(item.getUUID()) == item
                    && level.isPositionEntityTicking(item.blockPosition())
                    && level.getChunkSource().getChunkNow(item.chunkPosition().x, item.chunkPosition().z) != null;
        }
        @Override public RegionMailbox.Location<ResourceKey<Level>> capture() {
            level = server.getLevel(cell.dimension);
            if (version != epoch || level == null || !enabled() || !engine.canTickEntities(level)) return null;
            captured = level.getGameTime();
            AABB bounds = null;
            var sources = new ArrayList<ItemEntity>();
            for (var request : requests) {
                if (!(level.getEntity(request.id) instanceof ItemEntity item) || !valid(item)) continue;
                if (item.chunkPosition().x != request.x || item.chunkPosition().z != request.z || !stationary(item)) {
                    moved++;
                    continue;
                }
                sources.add(item);
                bounds = bounds == null ? item.getBoundingBox() : bounds.minmax(item.getBoundingBox());
            }
            if (bounds == null) return null;
            if (sources.size() < engine.settings.minMergeItems()) {
                inline = true;
                for (var item : sources) if (valid(item)) ((ItemMergeAccess) item).regionforge$scan();
                fallback += sources.size();
                return null;
            }
            entities = level.getEntitiesOfClass(ItemEntity.class, bounds.inflate(.5, 0, .5), DropMerges::mergeable);
            var positions = new IdentityHashMap<ItemEntity, Integer>();
            var boxes = new ArrayList<DropGrid.Box>(entities.size());
            chunks = new long[entities.size()];
            for (var item : entities) {
                chunks[boxes.size()] = item.chunkPosition().toLong();
                positions.put(item, boxes.size());
                var b = item.getBoundingBox();
                boxes.add(new DropGrid.Box(Item.getId(item.getItem().getItem()), b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ));
            }
            List<Integer> indices = new ArrayList<>(sources.size());
            for (var source : sources) {
                Integer index = positions.get(source);
                if (index != null) indices.add(index);
            }
            if (indices.isEmpty()) return null;
            input = new DropGrid.Input(boxes, indices);
            scans += indices.size();
            var first = requests.get(0);
            return new RegionMailbox.Location<>(cell.dimension, first.x, first.z);
        }
        @Override public void compute() { output = DropGrid.search(input); }

        @Override public boolean commit() {
            if (epoch != version || !enabled() || server.getLevel(cell.dimension) != level
                    || level.getGameTime() - captured > 80 || !engine.canTickEntities(level)) return false;
            searches++;
            pairs += output.pairs();
            for (int row = 0; row < input.sources().size(); row++) {
                int origin = input.sources().get(row);
                ItemEntity source = entities.get(origin);
                if (!valid(source)) continue;
                if (!stationary(source) || chunks[origin] != source.chunkPosition().toLong()) {
                    moved++;
                    continue;
                }
                var access = (ItemMergeAccess) source;
                if (output.fallback()) {
                    access.regionforge$scan();
                    fallback++;
                    continue;
                }
                var range = source.getBoundingBox().inflate(.5, 0, .5);
                for (int index : output.neighbours()[row]) {
                    ItemEntity other = entities.get(index);
                    if (!valid(other) || chunks[index] != other.chunkPosition().toLong()
                            || !range.intersects(other.getBoundingBox())) continue;
                    access.regionforge$tryMerge(other);
                    if (other.isRemoved() || source.isRemoved()) merged++;
                    if (source.isRemoved() || !access.regionforge$canMerge()) break;
                }
            }
            return true;
        }
    }

    public String status() {
        int queued;
        synchronized (pending) { queued = pending.size(); }
        return "independentMerges=" + enabled() + " mergePending=" + queued + " mergeScans=" + scans
                + " mergeSearches=" + searches + " mergePairs=" + pairs + " mergedItems=" + merged
                + " mergeStale=" + stale + " mergeMoved=" + moved + " mergeFallback=" + fallback;
    }
}

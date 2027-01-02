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

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;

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
    private record Request(UUID id, Cell cell, int x, int z, WeakReference<ItemEntity> source) {}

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
            var old = pending.get(id);
            if (old != null) return old.source.refersTo(entity);
            if (pending.size() >= LIMIT) return false;
            var cell = new Cell(level.dimension(), Math.floorDiv(pos.x, size), Math.floorDiv(pos.z, size));
            var request = new Request(id, cell, pos.x, pos.z, new WeakReference<>(entity));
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
        long version = epoch;
        var batches = cells.entrySet().iterator();
        while (batches.hasNext() && version == epoch) {
            var cell = batches.next();
            try {
                var batch = new Batch(cell.getKey(), cell.getValue(), version);
                if (batch.requests.size() < engine.settings.minMergeItems()) {
                    // Scan small cells inline without consuming a clock ticket.
                    batch.capture();
                    release(batch.requests);
                    continue;
                }
                var task = engine.clocks.submit(batch, 1);
                task.result().whenComplete((outcome, failure) -> {
                    release(batch.requests);
                    if (failure != null) RegionForge.LOG.error("Detached item search failed. Items retained.", failure);
                    if (outcome != RegionTask.Outcome.COMMITTED && !batch.inline) stale += batch.requests.size();
                });
            } catch (Throwable failure) {
                // Earlier submissions retain their requests until their completion callbacks run.
                release(cell.getValue());
                while (batches.hasNext()) release(batches.next().getValue());
                throw failure;
            }
        }
    }

    private void release(List<Request> requests) {
        synchronized (pending) {
            for (var r : requests) if (pending.get(r.id) == r) pending.remove(r.id);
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
            if (version != epoch || item.level() != level || !mergeable(item) || level.getEntity(item.getUUID()) != item
                    || !level.isPositionEntityTicking(item.blockPosition())) return false;
            var cache = level.getChunkSource();
            var pos = item.chunkPosition();
            try { return cache.getChunkNow(pos.x, pos.z) != null; }
            catch (CancellationException | CompletionException unavailable) { return false; }
        }
        @Override public RegionMailbox.Location<ResourceKey<Level>> capture() {
            level = server.getLevel(cell.dimension);
            if (version != epoch || level == null || !enabled() || !engine.canTickEntities(level)) return null;
            captured = level.getGameTime();
            AABB bounds = null;
            var sources = new ArrayList<ItemEntity>();
            for (var request : requests) {
                if (!(level.getEntity(request.id) instanceof ItemEntity item) || !request.source.refersTo(item) || !valid(item)) continue;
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
                for (var item : sources) {
                    if (version != epoch) break;
                    if (valid(item) && version == epoch) {
                        ((ItemMergeAccess) item).regionforge$scan();
                        fallback++;
                    }
                }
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
                if (epoch != version) return false;
                int origin = input.sources().get(row);
                ItemEntity source = entities.get(origin);
                if (!valid(source)) continue;
                if (!stationary(source) || chunks[origin] != source.chunkPosition().toLong()) {
                    moved++;
                    continue;
                }
                var access = (ItemMergeAccess) source;
                if (output.fallback()) {
                    if (epoch != version) return false;
                    access.regionforge$scan();
                    fallback++;
                    continue;
                }
                var box = source.getBoundingBox();
                var range = box.inflate(.5, 0, .5);
                for (int index : output.neighbours()[row]) {
                    ItemEntity other = entities.get(index);
                    if (!valid(other)) continue;
                    // A previous merge or target callback can replace or move the source within this row.
                    if (!valid(source)) break;
                    if (!stationary(source) || chunks[origin] != source.chunkPosition().toLong()) {
                        moved++;
                        break;
                    }
                    var current = source.getBoundingBox();
                    if (current != box) {
                        box = current;
                        range = box.inflate(.5, 0, .5);
                    }
                    if (chunks[index] != other.chunkPosition().toLong() || level.getEntity(other.getUUID()) != other
                            || !range.intersects(other.getBoundingBox())) continue;
                    if (epoch != version) return false;
                    access.regionforge$tryMerge(other);
                    if (other.isRemoved() || source.isRemoved()) merged++;
                    if (epoch != version) return false;
                    if (source.isRemoved()) break;
                }
            }
            return version == epoch;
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

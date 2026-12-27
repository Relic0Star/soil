package dev.regionforge.core;

import java.util.*;

/**
 * Frozen topology for one dimension and phase. Occupied cells that touch,
 * including diagonals, form one owner. Rebuilding at each barrier lets an
 * empty bridge split two owners immediately, without migrating live objects.
 */
public final class RegionPlan<T> {
    public record Group<T>(int cellX, int cellZ, List<T> items, long weight) {}
    private final int cellChunks;
    private final Map<Long, Cell> cells = new LinkedHashMap<>();
    private final List<Entry<T>> input = new ArrayList<>();
    private boolean sealed;

    private static final class Cell {
        final int x, z;
        Cell parent = this;
        int size = 1;
        Cell(int x, int z) { this.x = x; this.z = z; }
        Cell root() {
            Cell node = this;
            while (node != node.parent) {
                node.parent = node.parent.parent;
                node = node.parent;
            }
            return node;
        }
        void join(Cell other) {
            Cell a = root(), b = other.root();
            if (a == b) return;
            if (a.size < b.size) { Cell tmp = a; a = b; b = tmp; }
            b.parent = a;
            a.size += b.size;
        }
    }
    private record Entry<T>(Cell cell, T value, int weight) {}
    private static final class Bucket<T> {
        final List<T> items = new ArrayList<>();
        long weight;
    }

    public RegionPlan(int cellChunks) {
        if (cellChunks < 1 || cellChunks > 1024) throw new IllegalArgumentException("cellChunks must be 1..1024");
        this.cellChunks = cellChunks;
    }

    public static long pack(int x, int z) { return (x & 0xffffffffL) | ((long) z << 32); }

    public void add(int chunkX, int chunkZ, int weight, T item) {
        if (sealed) throw new IllegalStateException("Region plan already sealed");
        if (weight <= 0) throw new IllegalArgumentException("Non-positive weight");
        Objects.requireNonNull(item);
        int x = Math.floorDiv(chunkX, cellChunks), z = Math.floorDiv(chunkZ, cellChunks);
        long key = pack(x, z);
        Cell cell = cells.get(key);
        if (cell == null) {
            cell = new Cell(x, z);
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                long nx = (long) x + dx, nz = (long) z + dz;
                if ((int) nx != nx || (int) nz != nz) continue;
                Cell neighbor = cells.get(pack((int) nx, (int) nz));
                if (neighbor != null) cell.join(neighbor);
            }
            cells.put(key, cell);
        }
        input.add(new Entry<>(cell, item, weight));
    }

    /** Stable in-group order. Larger groups go first to avoid a long tail. */
    public List<Group<T>> seal() {
        if (sealed) throw new IllegalStateException("Region plan already sealed");
        sealed = true;
        var buckets = new LinkedHashMap<Cell, Bucket<T>>();
        for (var entry : input) {
            var b = buckets.computeIfAbsent(entry.cell.root(), ignored -> new Bucket<>());
            b.items.add(entry.value);
            b.weight += entry.weight;
        }
        List<Group<T>> groups = new ArrayList<>(buckets.size());
        buckets.forEach((cell, b) -> groups.add(new Group<>(cell.x, cell.z, List.copyOf(b.items), b.weight)));
        groups.sort(Comparator.<Group<T>>comparingLong(Group::weight).reversed());
        return List.copyOf(groups);
    }
}

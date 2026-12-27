package dev.regionforge.core;

import java.util.*;

/**
 * Broad phase of vanilla item merging. Indices always refer to the original
 * capture order. No UUID, Level, ItemStack, capability or entity crosses into
 * the search. A dense or unusual group requests the original owner-side scan.
 */
public final class DropGrid {
    private DropGrid() {}
    public record Box(int kind, double x0, double y0, double z0, double x1, double y1, double z1) {
        boolean ordinary() {
            return x1 >= x0 && x1 - x0 <= 0.5 && z1 >= z0 && z1 - z0 <= 0.5
                    && y1 >= y0 && Math.abs(x0) < 32_000_000 && Math.abs(z0) < 32_000_000;
        }
        int x() { return (int) Math.floor((x0 + x1) * 0.5); }
        int z() { return (int) Math.floor((z0 + z1) * 0.5); }
        boolean intersects(Box b) {
            return kind == b.kind && x0 - .5 < b.x1 && x1 + .5 > b.x0
                    && z0 - .5 < b.z1 && z1 + .5 > b.z0 && y0 < b.y1 && y1 > b.y0;
        }
    }
    public record Input(List<Box> boxes, List<Integer> sources) {
        public Input {
            boxes = List.copyOf(boxes);
            sources = List.copyOf(sources);
            for (int index : sources) Objects.checkIndex(index, boxes.size());
        }
    }
    public record Result(int[][] neighbours, int pairs, boolean fallback) {}
    private static final Result FALLBACK = new Result(new int[0][], 0, true);
    private static final int[] NONE = {};

    public static Result search(Input input) {
        var boxes = input.boxes();
        if (boxes.size() > 4096) return FALLBACK;
        Map<Long, List<Integer>> cells = new HashMap<>();
        for (int i = 0; i < boxes.size(); i++) {
            Box b = boxes.get(i);
            if (!b.ordinary()) return FALLBACK;
            cells.computeIfAbsent(RegionPlan.pack(b.x(), b.z()), k -> new ArrayList<>()).add(i);
        }
        int[][] rows = new int[input.sources().size()][];
        int[] scratch = new int[boxes.size()];
        int total = 0;
        for (int i = 0; i < rows.length; i++) {
            int index = input.sources().get(i), size = 0;
            var b = boxes.get(index);
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                var bucket = cells.get(RegionPlan.pack(b.x() + dx, b.z() + dz));
                if (bucket == null) continue;
                for (int j : bucket) {
                    if (j != index && b.intersects(boxes.get(j))) {
                        if (++total > 65536) return FALLBACK;
                        scratch[size++] = j;
                    }
                }
            }
            if (size > 1) Arrays.sort(scratch, 0, size);
            rows[i] = size == 0 ? NONE : Arrays.copyOf(scratch, size);
        }
        return new Result(rows, total, false);
    }
}

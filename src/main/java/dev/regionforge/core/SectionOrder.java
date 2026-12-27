package dev.regionforge.core;

/**
 * Section keys use signed X, then unsigned Z and unsigned Y. Direct
 * enumeration must preserve that order, especially at the zero planes.
 * Keep the indexed path bounded even for badly formed query boxes.
 */
public final class SectionOrder {
    private SectionOrder() {}
    private static final int LIMIT = 24;

    public static boolean small(int x, int y, int z, int endX, int endY, int endZ) {
        if (x < -1_875_001 || endX > 1_875_001 || z < -1_875_001 || endZ > 1_875_001
                || y < -32_768 || endY > 32_767 || x > endX || y > endY || z > endZ) return false;
        int width = endX - x + 1, height = endY - y + 1, depth = endZ - z + 1;
        return width <= LIMIT && height <= LIMIT && depth <= LIMIT && width * height * depth <= LIMIT;
    }

    /** Map the zero-based ordinal into the encoded order within [min, max]. */
    public static int coordinate(int min, int max, int ordinal) {
        if (min >= 0 || max < 0) return min + ordinal;
        return ordinal <= max ? ordinal : min + ordinal - max - 1;
    }
}

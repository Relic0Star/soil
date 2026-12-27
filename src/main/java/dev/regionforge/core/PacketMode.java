package dev.regionforge.core;

import java.util.zip.Deflater;

/** Keep the game's framing, threshold, compressor ownership and queue order. */
public final class PacketMode {
    private PacketMode() {}
    public static final int MIN = 8192;
    public static final int MAX = 512 * 1024;

    public static boolean fast(boolean allowed, int bytes, int threshold) {
        return allowed && threshold >= 0 && bytes >= threshold && bytes >= MIN && bytes <= MAX;
    }

    /** Only between completed zlib streams on the same connection. */
    public static void apply(Deflater deflater, boolean enabled) {
        deflater.setLevel(enabled ? Deflater.BEST_SPEED : Deflater.DEFAULT_COMPRESSION);
    }
}

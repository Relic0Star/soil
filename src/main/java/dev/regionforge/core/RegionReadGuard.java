package dev.regionforge.core;

import java.io.*;
import java.util.*;

/** Shape checks only. Do not invoke a custom map, decoder or byte source. */
public final class RegionReadGuard {
    private RegionReadGuard() {}

    public static boolean nativeMap(Map<?,?> pending) {
        return pending!=null && pending.getClass()==LinkedHashMap.class;
    }
    public static boolean memory(byte codec,InputStream raw,DataInputStream decoded) {
        // Only stock gzip, deflate and uncompressed data in a private array.
        return codec>=1 && codec<=3 && raw!=null && raw.getClass()==ByteArrayInputStream.class
                && decoded!=null && decoded.getClass()==DataInputStream.class;
    }
}

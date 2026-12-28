package dev.regionforge.core;

import java.util.List;

/** Compare the event's final sequence without retaining any object.
 * An equal list can still contain different entries with different behavior. */
public final class SpawnTables {
    private SpawnTables() {}

    public static boolean unchanged(List<?> original,List<?> updated,Class<?> exactType) {
        int size=original.size();
        if(size!=updated.size())return false;
        for(int i=0;i<size;i++){
            Object entry=original.get(i);
            if(entry==null || entry!=updated.get(i) || entry.getClass()!=exactType)return false;
        }
        return true;
    }
}

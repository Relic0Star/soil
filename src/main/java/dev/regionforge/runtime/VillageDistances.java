package dev.regionforge.runtime;

/**
 * Read-only view of a single vanilla POI distance graph. No section loading,
 * tickets, iteration or graph propagation may happen through this interface.
 * A caller must hold its level's live read lease for the entire operation.
 */
public interface VillageDistances {
    int PENDING = -1;
    int regionforge$readSettled(long section);

    interface Source {
        void regionforge$attachDistances(VillageDistances graph);
    }
}

package dev.regionforge.core;

import java.util.Collection;
import java.util.Set;

/**
 * Decide once per Mixin configuration, before a game class is transformed.
 * All members of a redirect/accessor family must receive the same decision.
 * No names from the operator's trust lists grant vanilla-only optimizations.
 */
public enum BootMixins {
    STANDARD, MODDED, UNKNOWN, BYPASS;

    private static final String PACKAGE="dev.regionforge.mixin.";
    private static final Set<String> BASE=Set.of("minecraft","forge","regionforge");
    private static final Set<String> STANDARD_ONLY=Set.of(
        "StoredHeightMixin","SupportingBlockMixin","BlockPageMixin","EntityDataMixin",
        "GoalAccess","TemptPlayerMixin","LookPlayerMixin","HostilePlayerMixin",
        "TrackingCallMixin","TrackingRangeMixin","TrackingWindowMixin","TrackingMapAccess",
        "SpawnCandidateMixin","LocalCapAccess","MobCountAccess","LocalCapMixin",
        "SpawnTableMixin","SpawnWeightAccess","SectionQueryMixin","WalkNeighbourMixin",
        "PacketCompressionMixin","LandingOrderMixin");

    public static BootMixins inspect(Collection<String> ids) {
        boolean incomplete=false;
        for(String id:ids) {
            if(id==null || id.isBlank()) incomplete=true;
            else if(!BASE.contains(id)) return MODDED;
        }
        return !incomplete && ids.containsAll(BASE) ? STANDARD : UNKNOWN;
    }

    public boolean apply(String name) {
        if(this==BYPASS) return false;
        // The vanilla-only neighbour filter remains untouched in a clean
        // installation. UNKNOWN keeps both guards until runtime discovery.
        if(this==STANDARD && (PACKAGE+"ActorPathMixin").equals(name)) return false;
        return this!=MODDED || !name.startsWith(PACKAGE) || !STANDARD_ONLY.contains(name.substring(PACKAGE.length()));
    }
    public int skipped() { return this==MODDED ? STANDARD_ONLY.size() : 0; }
}

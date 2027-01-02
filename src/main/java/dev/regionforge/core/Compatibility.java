package dev.regionforge.core;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Gate each subsystem independently. A new or unlisted ID vetoes only the
 * affected feature. A binary profile requires the exact whole combination,
 * including the nested MixinExtras dependency. Trust never propagates from
 * one gate to another. The global legacy list remains the explicit override.
 */
public final class Compatibility {
    public enum Feature {
        DIMENSIONS("dimensions"), ENTITIES("entities"), SCHEDULED("scheduled"), RANDOM("random"),
        MACHINES("machines"), HOPPERS("hoppers"), FURNACES("furnaces"), CAMPFIRES("campfires");
        public final String key;
        Feature(String key) { this.key = key; }
    }
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_]{1,63}");
    private static final Map<String,String> UTILITY = Map.of(
        "clumps","8af01712c0dc32cebaff31795ca6d223fddff2ea9b1f5efbd9c3a586a0dacbc0",
        "ferritecore","9c2c9396a49e796d88497758caa4637d2bcbb433c318e2dd9cebcffbaf0f6c54",
        "modernfix","df4e60251b15156d095e54a053aac5570efca32ab56db986c7b6702c7ea30120",
        "mixinextras","9d48cb0a40299d283248fdad8b02c6d175c45b27f9bec48ef63d7ee8a4ee3066");
    private final EnumMap<Feature,SortedSet<String>> missing = new EnumMap<>(Feature.class);
    private final SortedMap<String,String> inventory;
    private final String profile;

    public record Review(boolean utility, Map<Feature,Set<String>> approved) {
        public Review {
            var copy = new EnumMap<Feature,Set<String>>(Feature.class);
            approved.forEach((f,v) -> copy.put(f,Set.copyOf(v)));
            approved = Collections.unmodifiableMap(copy);
        }
        public static Review strict() { return new Review(false, Map.of()); }
        public static Review parse(Properties p) {
            String profile = p.getProperty("compatibility-profile","strict").trim();
            if (!Set.of("strict","utility").contains(profile)) throw new IllegalArgumentException("Unknown compatibility profile");
            var explicit = new EnumMap<Feature,Set<String>>(Feature.class);
            for (var name:p.stringPropertyNames()) if (name.startsWith("reviewed-mods.")) {
                String key = name.substring("reviewed-mods.".length());
                Feature f = Arrays.stream(Feature.values()).filter(x->x.key.equals(key)).findFirst()
                        .orElseThrow(()->new IllegalArgumentException("Unknown compatibility key: " + name));
                var ids = new TreeSet<String>();
                for (String raw:p.getProperty(name).split(",")) {
                    String id = raw.trim();
                    if (id.isEmpty()) continue;
                    if (!ID.matcher(id).matches()) throw new IllegalArgumentException("Invalid mod ID for " + key);
                    ids.add(id);
                }
                explicit.put(f,Set.copyOf(ids));
            }
            return new Review(profile.equals("utility"), explicit);
        }
    }

    public Compatibility(Settings settings, Collection<String> installed, Map<String,String> digests) {
        var review = settings.review();
        var ids = new TreeSet<>(installed);
        ids.removeAll(Set.of("minecraft","forge","regionforge"));
        boolean exact = review.utility() && ids.equals(UTILITY.keySet()) && UTILITY.equals(digests);
        profile = !review.utility() ? "strict" : exact ? "utility" : "mismatch";
        // Explain an exact-set mismatch without retaining a path or digest.
        // The inventory is descriptive only. A single match grants no access.
        var entries = new TreeMap<String,String>();
        for (String id : ids) entries.put(id, review.utility() ? "extra" : "unchecked");
        if (review.utility()) UTILITY.forEach((id, expected) -> {
            String actual = digests.get(id);
            entries.put(id, !ids.contains(id) ? "missing" : actual == null ? "unreadable"
                    : expected.equals(actual) ? "match" : "different");
        });
        inventory = Collections.unmodifiableSortedMap(entries);
        for (Feature feature : Feature.values()) {
            var rest = new TreeSet<>(settings.untrusted(installed));
            rest.removeAll(review.approved().getOrDefault(feature,Set.of()));
            if (exact && (feature==Feature.FURNACES || feature==Feature.CAMPFIRES)) rest.clear();
            missing.put(feature,Collections.unmodifiableSortedSet(rest));
        }
    }

    public boolean allows(Feature feature) { return missing.get(feature).isEmpty(); }
    public SortedSet<String> blocked(Feature feature) { return missing.get(feature); }
    public String profile() { return profile; }
    public SortedMap<String,String> inventory() { return inventory; }
    public static Set<String> profileIds() { return UTILITY.keySet(); }
    public List<String> explain() {
        var result=new ArrayList<String>();
        result.add("compatProfile="+profile+" (mod review only, settings and runtime guards still apply)");
        for (var f:Feature.values()) {
            var ids=blocked(f);
            String reason=ids.isEmpty()?"clear":String.join(",",ids.stream().limit(12).toList())+(ids.size()>12?",...":"");
            result.add("feature="+f.key+" blockedBy="+reason);
        }
        result.add("Hoppers also require machines. Fast tracking always requires a Forge-only mod set plus RegionForge.");
        return List.copyOf(result);
    }
}

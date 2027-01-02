package dev.regionforge.core;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/** For an already cached, immutable, indexed list in its owning thread.
 * Counts and the vanilla category rule remain live. The caller treats a
 * null rule result as a request to run the complete original check. */
public final class CapScan {
    private CapScan() {}

    public static <P,T,C> Boolean test(List<P> players, Map<P,T> counts, C category,
                                       BiFunction<T,C,Boolean> rule) {
        for(int i=0,n=players.size();i<n;i++){
            T entry=counts.get(players.get(i));
            if(entry==null)return true;
            Boolean allowed=rule.apply(entry,category);
            if(allowed==null || allowed)return allowed;
        }
        return false;
    }
}

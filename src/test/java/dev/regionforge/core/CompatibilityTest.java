package dev.regionforge.core;

import java.util.*;
import static dev.regionforge.core.Compatibility.Feature.*;

final class CompatibilityTest {
    private int count;
    private void check(boolean value,String reason) {
        if (!value) throw new AssertionError(reason);
        count++;
    }
    int run() {
        Set<String> base=Set.of("minecraft","forge","regionforge");
        Set<String> installed=Set.of("minecraft","forge","regionforge","first","second");
        var blank = new Properties();
        var defaults=Settings.parse(blank,8);
        var vanilla=new Compatibility(defaults,base,Map.of());
        var strict=new Compatibility(defaults,installed,Map.of());
        check(vanilla.inventory().isEmpty(),"base IDs excluded");
        check(strict.inventory().equals(Map.of("first","unchecked","second","unchecked")),"strict inventory");
        try { strict.inventory().clear(); throw new AssertionError("mutable inventory"); }
        catch (UnsupportedOperationException expected) { check(strict.inventory().size()==2,"frozen inventory"); }
        var many=new ArrayList<>(base);
        for(int i=0;i<35;i++)many.add("extension"+i);
        var large=new Compatibility(defaults,many,Map.of());
        check(large.inventory().keySet().equals(large.blocked(ENTITIES)) && large.inventory().size()==35,"no truncated IDs");
        check(defaults.playerClocks() && defaults.campfireClocks(),"clock defaults");
        check(!Settings.disabled().playerClocks() && !Settings.disabled().campfireClocks(),"fail-closed clock defaults");
        for (var f:values()) {
            check(vanilla.allows(f) && !strict.allows(f),"vanilla and strict");
            check(strict.blocked(f).equals(Set.of("first","second")),"blocker inventory");
            for (var operatorGlobal:List.of(true,false)) {
                var props=new Properties();
                props.setProperty("reviewed-mods."+f.key,"first");
                props.setProperty("trusted-mods",operatorGlobal?"second":"");
                var rule=new Compatibility(Settings.parse(props,8),installed,Map.of());
                props.setProperty("reviewed-mods."+f.key,"second,first");
                for (var other:values()) {
                    check(rule.allows(other)==(operatorGlobal && other==f),"review leaked across features");
                    check(other==f || rule.blocked(other).contains("first"),"operator alias affected another feature");
                }
                var after=new Compatibility(Settings.parse(props,8),installed,Map.of());
                check(after.allows(f),"specific review ignored");
                var additional=new Compatibility(Settings.parse(props,8),Set.of("first","second","third"),Map.of());
                check(!additional.allows(f) && additional.blocked(f).equals(Set.of("third")),"new mod did not veto");
            }
        }
        var utility=new Properties();
        utility.setProperty("compatibility-profile","utility");
        var allow=Settings.parse(utility,8);
        var hashes=new HashMap<String,String>();
        hashes.put("clumps","8af01712c0dc32cebaff31795ca6d223fddff2ea9b1f5efbd9c3a586a0dacbc0");
        hashes.put("ferritecore","9c2c9396a49e796d88497758caa4637d2bcbb433c318e2dd9cebcffbaf0f6c54");
        hashes.put("modernfix","df4e60251b15156d095e54a053aac5570efca32ab56db986c7b6702c7ea30120");
        hashes.put("mixinextras","9d48cb0a40299d283248fdad8b02c6d175c45b27f9bec48ef63d7ee8a4ee3066");
        var expected=new TreeSet<>(hashes.keySet());
        expected.addAll(base);
        var matched=new Compatibility(allow,expected,hashes);
        check(matched.profile().equals("utility"),"profile matching");
        check(matched.inventory().size()==4 && matched.inventory().values().stream().allMatch("match"::equals),"verified inventory");
        for (var f:values()) check(matched.allows(f)==(f==CAMPFIRES || f==FURNACES),"profile scope "+f);
        for (String bad : List.copyOf(hashes.keySet())) {
            for (int defect=0;defect<4;defect++) {
                var changed=new HashMap<>(hashes);
                var ids=new TreeSet<>(expected);
                switch (defect) {
                    case 0 -> changed.remove(bad);
                    case 1 -> changed.put(bad,"0".repeat(64));
                    case 2 -> ids.remove(bad);
                    case 3 -> ids.add("extra");
                }
                var denied=new Compatibility(allow,ids,changed);
                check(denied.profile().equals("mismatch"),"digest, ID or dependency mismatch");
                String id=defect==3?"extra":bad;
                String expectedState=List.of("unreadable","different","missing","extra").get(defect);
                check(expectedState.equals(denied.inventory().get(id)),"binary review reason "+defect);
                check(!denied.inventory().toString().contains(hashes.get(bad)),"no raw fingerprints");
                for (var f:values()) check(!denied.allows(f),"mismatched pack bypassed a guard");
            }
        }
        for(var pair:List.of("compatibility-profile=all","reviewed-mods.other=first","reviewed-mods.entities=*",
                "reviewed-mods.random=AAA","independent-campfires=ok","player-clocks=often","reviewed-mods.dimensions=abc def")) {
            var props=new Properties();
            props.setProperty(pair.split("=")[0],pair.split("=")[1]);
            try { Settings.parse(props,8); throw new AssertionError("accepted "+pair); }
            catch (IllegalArgumentException good) { count++; }
        }
        System.out.println("PASS eight feature gates, explicit overrides, binary profile, stale/missing/extra mods and invalid rules");
        return count;
    }
}

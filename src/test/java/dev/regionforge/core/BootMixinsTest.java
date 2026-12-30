package dev.regionforge.core;

import java.util.*;

/** No Minecraft classes or mod files are needed for the bootstrap decisions. */
final class BootMixinsTest {
    private int checks;
    private void check(boolean condition) {
        checks++;
        if (!condition) throw new AssertionError("boot mixin decision "+checks);
    }
    int run() {
        var standard=List.of("minecraft","forge","regionforge");
        check(BootMixins.inspect(standard)==BootMixins.STANDARD);
        check(BootMixins.inspect(List.of())==BootMixins.UNKNOWN);
        check(BootMixins.inspect(List.of("minecraft","forge"))==BootMixins.UNKNOWN);
        check(BootMixins.inspect(Arrays.asList("minecraft","forge","regionforge",null))==BootMixins.UNKNOWN);
        check(BootMixins.inspect(List.of("regionforge","another_mod"))==BootMixins.MODDED);
        check(BootMixins.inspect(List.of("forge","regionforge","minecraft","minecraft"))==BootMixins.STANDARD);
        for(String id:List.of("any_mod","regionforgeprobe","third_party_17","mixinextras","soilplugins","minecraft_extra")){
            var ids=new ArrayList<>(standard);
            ids.add(id);
            for(int n=0;n<ids.size();n++){
                Collections.rotate(ids,1);
                check(BootMixins.inspect(ids)==BootMixins.MODDED);
            }
        }
        String pkg="dev.regionforge.mixin.";
        check(!BootMixins.STANDARD.apply(pkg+"ActorPathMixin"));
        check(BootMixins.STANDARD.apply(pkg+"WalkNeighbourMixin"));
        check(BootMixins.MODDED.apply(pkg+"ActorPathMixin"));
        check(!BootMixins.MODDED.apply(pkg+"WalkNeighbourMixin"));
        check(BootMixins.UNKNOWN.apply(pkg+"ActorPathMixin") && BootMixins.UNKNOWN.apply(pkg+"WalkNeighbourMixin"));
        check(!BootMixins.BYPASS.apply(pkg+"ActorPathMixin"));
        check(BootMixins.STANDARD.apply("other.mixin.ActorPathMixin"));
        for(String name:List.of("BlockPageMixin","TrackingWindowMixin","TrackingCallMixin","TrackingRangeMixin",
                "LocalCapMixin","LocalCapAccess","SpawnTableMixin","SpawnWeightAccess","GoalAccess")){
            check(!BootMixins.MODDED.apply(pkg+name));
            check(BootMixins.STANDARD.apply(pkg+name));
            check(BootMixins.UNKNOWN.apply(pkg+name));
            check(!BootMixins.BYPASS.apply(pkg+name));
            check(BootMixins.MODDED.apply("other.mixin."+name));
            check(BootMixins.MODDED.apply(pkg+name+"Extra"));
        }
        for(String name:List.of("ReadMixin","LevelOwnerAccess","ChunkGuardMixin","LevelTicksMixin",
                "MachineMixin","ActorEntityMixin","FurnaceClockMixin","RandomSelectionMixin",
                "LoginRandomMixin","PendingStoreAccess","SaveMapAccess","FutureUnknownMixin")){
            check(BootMixins.MODDED.apply(pkg+name));
            check(!BootMixins.BYPASS.apply(pkg+name));
        }
        check(BootMixins.MODDED.skipped()==22);
        check(BootMixins.STANDARD.skipped()==0);
        return checks;
    }
}

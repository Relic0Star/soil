package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.SpawnTables;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.random.WeightedRandomList;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.biome.MobSpawnSettings.SpawnerData;
import net.minecraftforge.event.ForgeEventFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;

/** Only the final rebuild, after the event and its cancellation branch.
 * A changed list always takes the factory path. No RNG call or cache. */
// Yield to mandatory redirects (including ModernFix) on this exact call.
// require=0 permits our optional redirect to be skipped when another mod owns it.
@Mixin(value=ForgeEventFactory.class,remap=false,priority=900)
abstract class SpawnTableMixin {
    @Redirect(method="getPotentialSpawns",require=0,at=@At(value="INVOKE",
            target="Lnet/minecraft/util/random/WeightedRandomList;m_146328_(Ljava/util/List;)Lnet/minecraft/util/random/WeightedRandomList;"))
    private static WeightedRandomList<SpawnerData> regionforge$finishSpawns(
            List<SpawnerData> edited, LevelAccessor world, MobCategory category, BlockPos position,
            WeightedRandomList<SpawnerData> input) {
        var engine=RegionForge.engine();
        if(engine==null || !engine.spawnTables() || !(world instanceof ServerLevel level)
                || !engine.ownsTicks(level.getBlockTicks()) || input.getClass()!=WeightedRandomList.class
                || !(input instanceof SpawnWeightAccess before)
                || !SpawnTables.unchanged(input.unwrap(),edited,SpawnerData.class))
            return WeightedRandomList.create(edited);

        var check=engine.tableCheck();
        if(!check.ready()){
            var result=WeightedRandomList.create(edited);
            if(check.checkNext()){
                boolean equal=result instanceof SpawnWeightAccess after
                        && before.regionforge$totalWeight()==after.regionforge$totalWeight()
                        && result.unwrap().equals(input.unwrap());
                check.complete(equal);
            }
            return result;
        }
        engine.reusedSpawnTable(!edited.isEmpty());
        return input;
    }
}

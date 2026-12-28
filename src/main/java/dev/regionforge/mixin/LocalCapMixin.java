package dev.regionforge.mixin;

import com.google.common.collect.ImmutableList;
import dev.regionforge.RegionForge;
import dev.regionforge.core.CapScan;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LocalMobCapCalculator;
import net.minecraft.world.level.NaturalSpawner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Called only after the original global cap check. A miss lets Minecraft
 * populate its own player list. Never cache the outcome of a cap query. */
@Mixin(value=NaturalSpawner.SpawnState.class,remap=false)
abstract class LocalCapMixin {
    @Redirect(method="m_186548_",require=0,at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/LocalMobCapCalculator;m_186504_(Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/world/level/ChunkPos;)Z"))
    private boolean regionforge$checkLocalCap(LocalMobCapCalculator calculator, MobCategory category, ChunkPos pos) {
        var engine=RegionForge.engine();
        if(engine==null || !engine.localCapScan() || calculator.getClass()!=LocalMobCapCalculator.class
                || !(calculator instanceof LocalCapAccess access))return calculator.canSpawn(category,pos);
        // The overworld stays on the server thread while the Nether and
        // End can each have their own tick owner. Never borrow a calculator
        // from a different level, even on the same JVM thread.
        var source=access.regionforge$capSource();
        if(!(source instanceof TrackingMapAccess map))return calculator.canSpawn(category,pos);
        var level=map.regionforge$trackingLevel();
        if(!engine.ownsTicks(level.getBlockTicks()) || level.getChunkSource().chunkMap!=source)
            return calculator.canSpawn(category,pos);
        var nearby=access.regionforge$nearbyPlayers().get(pos.toLong());
        if(!(nearby instanceof ImmutableList<?>))return calculator.canSpawn(category,pos);
        Boolean allowed=CapScan.test(nearby,access.regionforge$liveCounts(),category,
                (counts,kind)->counts instanceof MobCountAccess live?live.regionforge$canSpawn(kind):null);
        if(allowed==null)return calculator.canSpawn(category,pos);
        var check=engine.localCapCheck();
        if(!check.ready()){
            boolean original=calculator.canSpawn(category,pos);
            if(check.checkNext())check.complete(original==allowed);
            return original;
        }
        engine.recordLocalCap(allowed);
        return allowed;
    }
}

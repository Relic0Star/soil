package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.SpawnGrid;
import dev.regionforge.runtime.TrackingWindow;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Iterator;
import java.util.Set;

/** Forge 47.4.32 PlayerMap exposes the same key set for every chunk. */
@Mixin(value=ChunkMap.class, remap=false)
abstract class SpawnCandidateMixin {
    @Shadow @Final private ServerLevel f_140133_;
    @Unique private SpawnGrid<ServerPlayer> regionforge$spawnGrid;
    @Unique private int regionforge$spawnEditing;

    @Unique private void regionforge$forgetSpawns() {
        if (regionforge$spawnGrid != null) {
            regionforge$spawnGrid.validity().invalidate();
            regionforge$spawnGrid = null;
        }
    }
    // updatePlayerStatus contains both membership writes. Ignore/unignore
    // only replace a boolean, so spectator state is read live by ChunkMap.
    @Inject(method="m_140192_",at=@At("HEAD"))
    private void regionforge$beforeMembership(ServerPlayer player, boolean added, CallbackInfo ci) {
        regionforge$spawnEditing++;
        regionforge$forgetSpawns();
    }
    @Inject(method="m_140192_",at=@At("RETURN"))
    private void regionforge$afterMembership(ServerPlayer player, boolean added, CallbackInfo ci) {
        regionforge$forgetSpawns();
        regionforge$spawnEditing--;
    }

    @Redirect(method="m_183879_",require=0,at=@At(value="INVOKE",target="Ljava/util/Set;iterator()Ljava/util/Iterator;"))
    private Iterator<ServerPlayer> regionforge$anySpawnPlayer(Set<ServerPlayer> players, ChunkPos pos) {
        return regionforge$spawnPlayers(players,pos,true);
    }
    @Redirect(method="m_183888_",require=0,at=@At(value="INVOKE",target="Ljava/util/Set;iterator()Ljava/util/Iterator;"))
    private Iterator<ServerPlayer> regionforge$listSpawnPlayers(Set<ServerPlayer> players, ChunkPos pos) {
        return regionforge$spawnPlayers(players,pos,false);
    }
    @Unique private Iterator<ServerPlayer> regionforge$spawnPlayers(Set<ServerPlayer> players, ChunkPos pos, boolean any) {
        if (Thread.currentThread() != ((LevelOwnerAccess) f_140133_).regionforge$getLevelThread())
            return players.iterator();
        var engine = RegionForge.engine();
        int size = players.size();
        if (engine == null || !engine.spawnFilter() || regionforge$spawnEditing != 0 || size < 4 || size > 64) {
            regionforge$forgetSpawns();
            return players.iterator();
        }
        var grid = regionforge$spawnGrid;
        if (grid == null || grid.size() != size || !grid.validity().valid()) {
            regionforge$forgetSpawns();
            grid = new SpawnGrid<>(size);
            for (var player : players) {
                if (player.getClass() != ServerPlayer.class || player.level() != f_140133_) {
                    grid.validity().invalidate();
                    return players.iterator();
                }
                var p = player.position();
                grid.add(player,p.x,p.z);
                ((TrackingWindow.Positioned) player).regionforge$watch(grid.validity(),p.x,p.z);
            }
            regionforge$spawnGrid = grid;
            engine.spawnBuild();
        }
        var cursor = grid.select(pos.x,pos.z);
        engine.spawnQuery(any,size - cursor.candidates());
        return cursor;
    }
}

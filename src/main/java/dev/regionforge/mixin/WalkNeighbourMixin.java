package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.WalkSection;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/** Only a neutral result can bypass the original neighbor visitor. */
@Mixin(value=WalkNodeEvaluator.class,remap=false)
abstract class WalkNeighbourMixin {
    @Unique private static WalkSection.Read<BlockState> regionforge$reader(LevelChunkSection section) {
        // LevelChunk normalizes all-air sections to AIR regardless of palette contents.
        return section.hasOnlyAir() ? (x,y,z)->Blocks.AIR.defaultBlockState() : section::getBlockState;
    }

    @Unique private static boolean regionforge$neutral(BlockState state, BlockGetter world, BlockPos pos) {
        // Only stock blocks with position-independent adjacent path checks.
        // Recheck tag-dependent fire and water rules for every new scan.
        var block=state.getBlock();
        if (block.getClass()!=Block.class && block.getClass()!=AirBlock.class
                && block!=Blocks.GRASS_BLOCK && block!=Blocks.DIRT_PATH) return false;
        var fluid=state.getFluidState();
        return fluid==Fluids.EMPTY.defaultFluidState()
                && state.getAdjacentBlockPathType(world,pos,null,BlockPathTypes.WALKABLE)==null
                && fluid.getAdjacentBlockPathType(world,pos,null,BlockPathTypes.WALKABLE)==null
                && !WalkNodeEvaluator.isBurningBlock(state) && !fluid.is(FluidTags.WATER)
                && !state.is(Blocks.CACTUS) && !state.is(Blocks.SWEET_BERRY_BUSH)
                && !state.is(Blocks.WITHER_ROSE) && !state.is(Blocks.POINTED_DRIPSTONE);
    }

    @Redirect(method="m_77604_",require=0,at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/pathfinder/WalkNodeEvaluator;m_77607_(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos$MutableBlockPos;Lnet/minecraft/world/level/pathfinder/BlockPathTypes;)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;"))
    private static BlockPathTypes regionforge$neighbours(BlockGetter level, BlockPos.MutableBlockPos cursor, BlockPathTypes type) {
        var engine=RegionForge.engine();
        if (engine==null || !engine.walkNeighbours() || type!=BlockPathTypes.WALKABLE
                || level.getClass()!=PathNavigationRegion.class)
            return WalkNodeEvaluator.checkNeighbourBlocks(level,cursor,type);
        int x=cursor.getX(),y=cursor.getY(),z=cursor.getZ();
        if (!WalkSection.inColumn(x,z) || level.isOutsideBuildHeight(y-1) || level.isOutsideBuildHeight(y+1)
                || !(((PathNavigationRegion)level).getChunkForCollisions(x>>4,z>>4) instanceof LevelChunk chunk)
                || chunk.getClass()!=LevelChunk.class || !(chunk.getLevel() instanceof ServerLevel world)
                || world.getClass()!=ServerLevel.class || world.isDebug()) {
            engine.walkFallback();
            return WalkNodeEvaluator.checkNeighbourBlocks(level,cursor,type);
        }
        var scope=LivePhase.scope();
        if (scope==null ? Thread.currentThread()!=((LevelOwnerAccess)world).regionforge$getLevelThread() : !scope.owns(world))
            return WalkNodeEvaluator.checkNeighbourBlocks(level,cursor,type);
        var lower=chunk.getSection(level.getSectionIndex(y-1));
        boolean vertical=!WalkSection.singleSection(y);
        var upper=vertical?chunk.getSection(level.getSectionIndex(y+1)):lower;
        boolean clear;
        if (lower.hasOnlyAir() && (lower==upper || upper.hasOnlyAir())) {
            clear=regionforge$neutral(Blocks.AIR.defaultBlockState(),level,cursor.set(x-1,y-1,z-1));
        } else {
            var low=regionforge$reader(lower);
            clear=WalkSection.clear(x,y,z,low,lower==upper?low:regionforge$reader(upper),
                    (state,px,py,pz)->regionforge$neutral(state,level,cursor.set(px,py,pz)));
        }
        if (!clear) {
            engine.walkFallback();
            return WalkNodeEvaluator.checkNeighbourBlocks(level,cursor.set(x,y,z),type);
        }
        var witness=engine.walkWitness();
        if (!witness.ready()) {
            boolean compare=witness.checkNext();
            var result=WalkNodeEvaluator.checkNeighbourBlocks(level,cursor.set(x,y,z),type);
            if (compare) {
                boolean same=result==type && cursor.getX()==x+1 && cursor.getY()==y+1 && cursor.getZ()==z+1;
                witness.complete(same);
                if (!same) RegionForge.LOG.error("[RegionForge] Path check mismatch. Using original neighbor scan until restart.");
            }
            return result;
        }
        cursor.set(x+1,y+1,z+1);
        engine.walkFast(scope!=null,vertical);
        return type;
    }
}

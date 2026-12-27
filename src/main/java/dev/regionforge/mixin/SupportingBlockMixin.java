package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.core.SupportBox;
import dev.regionforge.runtime.LivePhase;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AirBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Optional;
import java.util.List;
import java.util.ArrayList;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Narrow two block enumerations. Entity still handles the movement vector,
 * other entities, border, step height, support retry and final ground state. */
@Mixin(value=Entity.class, remap=false)
abstract class SupportingBlockMixin {
    @Redirect(method="m_289600_", require=0, at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/Level;m_285750_(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/Optional;"))
    private Optional<BlockPos> regionforge$support(Level level, Entity entity, AABB box) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.supportLookup() || level.getClass() != ServerLevel.class
                || entity.level() != level || level.isDebug()) return level.findSupportingBlock(entity, box);
        var scope = LivePhase.scope();
        if (scope == null ? Thread.currentThread() != ((LevelOwnerAccess)level).regionforge$getLevelThread()
                          : !scope.owns(level)) return level.findSupportingBlock(entity, box);
        var range = SupportBox.of(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
        var answer = range == null ? null : regionforge$findSupport(level, entity, box, range);
        if (answer == null) {
            engine.supportFallback();
            return level.findSupportingBlock(entity, box);
        }
        var check = engine.supportCheck();
        if (!check.ready()) {
            boolean reserved = check.checkNext();
            var original = level.findSupportingBlock(entity, box);
            if (reserved) {
                boolean matches = answer.equals(original);
                check.complete(matches);
                if (!matches) RegionForge.LOG.error("[RegionForge] Supporting block mismatch. Using the original search until restart.");
            }
            return original;
        }
        engine.supportFast(scope != null);
        return answer;
    }

    // null means unsupported. Optional.empty() is a verified absence of
    // support and must be passed through to the original second-query logic.
    @Unique private static Optional<BlockPos> regionforge$findSupport(Level level, Entity entity, AABB box, SupportBox r) {
        var chunk = regionforge$interior(level,r);
        if (chunk == null) return null;
        return regionforge$nearest(level,entity,box,r,chunk);
    }

    @Unique private static LevelChunk regionforge$interior(Level level, SupportBox r) {
        int low = r.y0()-1, high = r.y1()+1;
        if (level.isOutsideBuildHeight(low) || level.isOutsideBuildHeight(high)
                || !(level.getChunkForCollisions(r.x0()>>4, r.z0()>>4) instanceof LevelChunk chunk)
                || chunk.getClass() != LevelChunk.class || chunk.getLevel() != level) return null;
        // In the cursor's exterior layer the game considers only large
        // shapes and moving pistons. A negative palette test excludes both.
        int last = level.getSectionIndex(high);
        for (int i = level.getSectionIndex(low); i <= last; i++) {
            var section = chunk.getSection(i);
            if (section.getClass() != LevelChunkSection.class || (!section.hasOnlyAir()
                    && section.maybeHas(s -> s.hasLargeCollisionShape() || s.is(Blocks.MOVING_PISTON)))) return null;
        }
        return chunk;
    }

    @Unique private static Optional<BlockPos> regionforge$nearest(Level level, Entity entity, AABB box,
                                                                 SupportBox r, LevelChunk chunk) {
        var pos = new BlockPos.MutableBlockPos();
        BlockPos best = null;
        double nearest = Double.MAX_VALUE;
        for (int y = r.y0(); y <= r.y1(); y++) {
            var section = chunk.getSection(level.getSectionIndex(y));
            if (section.hasOnlyAir()) continue;
            for (int z = r.z0(); z <= r.z1(); z++) {
                for (int x = r.x0(); x <= r.x1(); x++) {
                    var state = section.getBlockState(x&15, y&15, z&15);
                    var block = state.getBlock();
                    if (block.getClass() == AirBlock.class) continue;
                    // Only these stock blocks have a known, context-free
                    // shape here. A slab or any other shape requires vanilla.
                    if (block.getClass() != Block.class && block != Blocks.GRASS_BLOCK) return null;
                    pos.set(x, y, z);
                    if (state.getCollisionShape(level, pos) != Shapes.block()) return null;
                    if (!box.intersects(x, y, z, x+1.0, y+1.0, z+1.0)) continue;
                    double distance = pos.distToCenterSqr(entity.position());
                    if (distance < nearest || distance == nearest && (best == null || best.compareTo(pos) < 0)) {
                        nearest = distance;
                        best = pos.immutable();
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    // Restrict this redirect to the block list inside collideBoundingBox.
    // The caller consumes that list immediately. Never change general world
    // collision queries, entity filtering, stepping or the axis solver.
    @Redirect(method="m_198894_", require=0, at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/Level;m_186434_(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/lang/Iterable;"))
    private static Iterable<VoxelShape> regionforge$movement(Level level, Entity entity, AABB box) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.movementLookup() || entity == null || level.getClass() != ServerLevel.class
                || entity.level() != level || level.isDebug()) return level.getBlockCollisions(entity,box);
        var scope = LivePhase.scope();
        if (scope == null ? Thread.currentThread() != ((LevelOwnerAccess)level).regionforge$getLevelThread()
                          : !scope.owns(level)) return level.getBlockCollisions(entity,box);
        var r = SupportBox.movement(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ);
        var chunk = r == null ? null : regionforge$interior(level,r);
        var shapes = chunk == null ? null : regionforge$movementShapes(level,chunk,r,box);
        if (shapes == null) {
            engine.movementFallback();
            return level.getBlockCollisions(entity,box);
        }
        var check = engine.movementCheck();
        if (!check.ready()) {
            if (!check.checkNext()) return level.getBlockCollisions(entity,box);
            var original = new ArrayList<VoxelShape>();
            level.getBlockCollisions(entity,box).forEach(original::add);
            boolean matches = original.size() == shapes.size();
            for (int i=0; matches && i<shapes.size(); i++)
                matches = original.get(i).toAabbs().equals(shapes.get(i).toAabbs());
            check.complete(matches);
            if (!matches) RegionForge.LOG.error("[RegionForge] Movement shape mismatch. Using the original search until restart.");
            return original;
        }
        engine.movementFast(scope != null,shapes.isEmpty());
        return shapes;
    }

    @Unique private static List<VoxelShape> regionforge$movementShapes(Level level, LevelChunk chunk,
                                                                      SupportBox r, AABB box) {
        // Cursor3D enumerates x first, then y, then z. Keep this order even
        // when it encounters multiple touching blocks. No coordinate cache.
        VoxelShape first = null;
        ArrayList<VoxelShape> many = null;
        BlockPos.MutableBlockPos pos = null;
        for (int z=r.z0(); z<=r.z1(); z++) {
            for (int y=r.y0(); y<=r.y1(); y++) {
                var section = chunk.getSection(level.getSectionIndex(y));
                if (section.hasOnlyAir()) continue;
                for (int x=r.x0(); x<=r.x1(); x++) {
                    var state = section.getBlockState(x&15,y&15,z&15);
                    var block = state.getBlock();
                    if (block.getClass() == AirBlock.class) continue;
                    if (block.getClass() != Block.class && block != Blocks.GRASS_BLOCK) return null;
                    if (!box.intersects(x,y,z,x+1.0,y+1.0,z+1.0)) continue;
                    if (pos == null) pos = new BlockPos.MutableBlockPos();
                    if (state.getCollisionShape(level,pos.set(x,y,z)) != Shapes.block()) return null;
                    var moved = Shapes.block().move(x,y,z);
                    if (first == null) first = moved;
                    else {
                        if (many == null) {
                            many = new ArrayList<>(4);
                            many.add(first);
                        }
                        many.add(moved);
                    }
                }
            }
        }
        return many != null ? many : first == null ? List.of() : List.of(first);
    }
}

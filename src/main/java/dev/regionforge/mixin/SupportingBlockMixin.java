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
        var range = SupportBox.of(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ,engine.supportBorderEnabled());
        var answer = range == null ? null : regionforge$findSupport(level, entity, box, range);
        if (answer == null) {
            engine.supportFallback();
            return level.findSupportingBlock(entity, box);
        }
        var check = engine.supportCheck(range.border());
        if (!check.ready()) {
            boolean reserved = check.checkNext();
            var original = level.findSupportingBlock(entity, box);
            if (reserved) {
                boolean matches = answer.equals(original);
                check.complete(matches);
                if (!matches) RegionForge.LOG.error(range.border()
                        ? "[RegionForge] Border supporting block mismatch. Border support search disabled until restart."
                        : "[RegionForge] Supporting block mismatch. Support search disabled until restart.");
            }
            return original;
        }
        engine.supportFast(range.border(),scope != null);
        return answer;
    }

    // null means unsupported. Optional.empty() is a verified absence of
    // support and must be passed through to the original second-query logic.
    @Unique private static Optional<BlockPos> regionforge$findSupport(Level level, Entity entity, AABB box, SupportBox r) {
        var border = r.crossesInterior() ? new LevelChunk[4] : null;
        var chunk = regionforge$primary(level,r,border);
        if (chunk == null) return null;
        return regionforge$nearest(level,entity,box,r,chunk,border);
    }

    // A border visit checks even the exterior-only neighbours. Never wait
    // for a pending chunk: a worker cannot release and reacquire its lease
    // halfway through validating this set. No reference outlives the call.
    @Unique private static LevelChunk regionforge$neighbours(Level level, SupportBox r, LevelChunk[] chunks) {
        int low = r.y0()-1, high = r.y1()+1;
        if (level.isOutsideBuildHeight(low) || level.isOutsideBuildHeight(high)) return null;
        LevelChunk primary = null;
        var cache = ((ServerLevel)level).getChunkSource();
        for (int z=r.lowZ(); z<=r.highZ(); z++) {
            for (int x=r.lowX(); x<=r.highX(); x++) {
                var current = cache.getChunkNow(x,z);
                if (current == null || current.getPos().x != x || current.getPos().z != z
                        || regionforge$checked(level,current,low,high) == null) return null;
                if (x == (r.x0()>>4) && z == (r.z0()>>4)) primary = current;
                if (chunks != null) chunks[x-r.lowX()+2*(z-r.lowZ())] = current;
            }
        }
        return primary;
    }

    @Unique private static LevelChunk regionforge$primary(Level level, SupportBox r, LevelChunk[] border) {
        if (r.border()) return regionforge$neighbours(level,r,border);
        int low = r.y0()-1, high = r.y1()+1;
        if (level.isOutsideBuildHeight(low) || level.isOutsideBuildHeight(high)
                || !(level.getChunkForCollisions(r.x0()>>4, r.z0()>>4) instanceof LevelChunk chunk)) return null;
        return regionforge$checked(level,chunk,low,high);
    }

    @Unique private static LevelChunk regionforge$checked(Level level, LevelChunk chunk, int low, int high) {
        if (chunk.getClass() != LevelChunk.class || chunk.getLevel() != level) return null;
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
                                                                 SupportBox r, LevelChunk chunk, LevelChunk[] border) {
        var pos = new BlockPos.MutableBlockPos();
        BlockPos best = null;
        double nearest = Double.MAX_VALUE;
        for (int y = r.y0(); y <= r.y1(); y++) {
            int index = level.getSectionIndex(y);
            var section = chunk.getSection(index);
            if (border == null && section.hasOnlyAir()) continue;
            for (int z = r.z0(); z <= r.z1(); z++) {
                for (int x = r.x0(); x <= r.x1(); x++) {
                    var local = border == null ? section : border[r.slot(x,z)].getSection(index);
                    var state = local.getBlockState(x&15, y&15, z&15);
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
        var r = SupportBox.movement(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ,engine.movementBorderEnabled());
        var border = r != null && r.crossesInterior() ? new LevelChunk[4] : null;
        var chunk = r == null ? null : regionforge$primary(level,r,border);
        var shapes = chunk == null ? null : regionforge$movementShapes(level,chunk,r,box,border);
        if (shapes == null) {
            engine.movementFallback();
            return level.getBlockCollisions(entity,box);
        }
        var check = engine.movementCheck(r.border());
        if (!check.ready()) {
            if (!check.checkNext()) return level.getBlockCollisions(entity,box);
            var original = new ArrayList<VoxelShape>();
            level.getBlockCollisions(entity,box).forEach(original::add);
            boolean matches = original.size() == shapes.size();
            for (int i=0; matches && i<shapes.size(); i++)
                matches = original.get(i).toAabbs().equals(shapes.get(i).toAabbs());
            check.complete(matches);
            if (!matches) RegionForge.LOG.error(r.border()
                    ? "[RegionForge] Border movement shape mismatch. Border movement search disabled until restart."
                    : "[RegionForge] Movement shape mismatch. Movement search disabled until restart.");
            return original;
        }
        engine.movementFast(r.border(),scope != null,shapes.isEmpty());
        return shapes;
    }

    @Unique private static List<VoxelShape> regionforge$movementShapes(Level level, LevelChunk chunk,
                                                                      SupportBox r, AABB box, LevelChunk[] border) {
        // Cursor3D enumerates x first, then y, then z. Keep this order even
        // when it encounters multiple touching blocks. No coordinate cache.
        VoxelShape first = null;
        ArrayList<VoxelShape> many = null;
        BlockPos.MutableBlockPos pos = null;
        for (int z=r.z0(); z<=r.z1(); z++) {
            for (int y=r.y0(); y<=r.y1(); y++) {
                int index = level.getSectionIndex(y);
                var section = chunk.getSection(index);
                if (border == null && section.hasOnlyAir()) continue;
                for (int x=r.x0(); x<=r.x1(); x++) {
                    var local = border == null ? section : border[r.slot(x,z)].getSection(index);
                    var state = local.getBlockState(x&15,y&15,z&15);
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

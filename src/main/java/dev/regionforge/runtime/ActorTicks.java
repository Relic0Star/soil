package dev.regionforge.runtime;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.core.RegionPlan;
import dev.regionforge.mixin.EntityStateAccess;
import dev.regionforge.mixin.FallingStateAccess;
import dev.regionforge.mixin.VillagerStateAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.GravelBlock;
import net.minecraft.world.level.block.SandBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.animal.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.*;
import java.util.function.*;

/**
 * Dispatch the original ServerLevel visitor including checkDespawn,
 * tickNonPassenger, Entity.tick and Forge events. Never pass a player,
 * vehicle, subclass, or entity with a pending portal through this path.
 *
 * The owner stops the iterator at every unsupported entry. Within a run
 * each 8+ chunk cell and its occupied neighbours have a single writer.
 * World mutations and chunk misses must pass through the owner gate.
 */
public final class ActorTicks {
    /** Only applied when the corresponding call sites survive other Mixins. */
    public interface ProtectedDrop {}
    public interface ProtectedFalling {}
    public interface ProtectedBody {}
    public interface ProtectedMotion {}
    public interface ProtectedJump {}
    public interface ProtectedClimb {}
    public interface ProtectedCollision {}
    public interface ProtectedTravel {}
    public interface ProtectedPath {}
    public interface ProtectedPassengers {}

    static boolean hooksReady() {
        return ProtectedPassengers.class.isAssignableFrom(ServerLevel.class)
                && ProtectedBody.class.isAssignableFrom(Entity.class)
                && ProtectedMotion.class.isAssignableFrom(Entity.class)
                && ProtectedCollision.class.isAssignableFrom(BlockCollisions.class)
                && ProtectedTravel.class.isAssignableFrom(LivingEntity.class);
    }
    static boolean dropHooksReady() {
        return ProtectedDrop.class.isAssignableFrom(ItemEntity.class);
    }
    static boolean livingHooksReady(boolean stockModSet) {
        return pathHooksReady(stockModSet) && ProtectedJump.class.isAssignableFrom(Entity.class)
                && ProtectedClimb.class.isAssignableFrom(LivingEntity.class);
    }
    static boolean pathHooksReady(boolean stockModSet) {
        return stockModSet || ProtectedPath.class.isAssignableFrom(WalkNodeEvaluator.class);
    }

    private final Engine engine;
    private final ServerLevel level;
    private final Consumer<Entity> visitor;
    private final ArrayList<Entity> pending = new ArrayList<>();
    private LivePhase phase;
    private long batches, groups;
    private int eligible;
    private record Visit(Entity entity, long chunk, boolean region) {}

    private ActorTicks(Engine engine, ServerLevel level, Consumer<Entity> visitor) {
        this.engine = engine;
        this.level = level;
        this.visitor = visitor;
    }

    public static void tick(Engine engine, ServerLevel level, EntityTickList list, Consumer<Entity> visitor) {
        if (!hooksReady()) {
            list.forEach(visitor);
            return;
        }
        var batch = new ActorTicks(engine, level, visitor);
        list.forEach(batch::accept);
        batch.flush();
        if (batch.batches != 0) {
            engine.recordActors(batch.batches, batch.groups, batch.phase);
        }
    }

    public static boolean stockItem(ItemStack stack) {
        if (stack.isEmpty()) return false;
        var item = stack.getItem();
        if (item.getClass().getModule() != Item.class.getModule()) return false;
        var id = ForgeRegistries.ITEMS.getKey(item);
        return id != null && id.getNamespace().equals("minecraft") && ForgeRegistries.ITEMS.getValue(id) == item;
    }

    // The carried block receives canSurvive, onLand and onBrokenAfterFall.
    // A modded FallingBlock subclass must keep its whole tick on the owner.
    static boolean stockGravity(Object block) {
        return (block == Blocks.SAND || block == Blocks.RED_SAND) && block.getClass() == SandBlock.class
                || block == Blocks.GRAVEL && block.getClass() == GravelBlock.class;
    }

    // Both the scheduled tick and the landing query the block *below*.
    // Forge's isFree calls into that block's virtual isAir implementation.
    public static boolean freeBelow(BlockState state) {
        var scope = LivePhase.scope();
        if (scope == null || scope.stockState(state)) return FallingBlock.isFree(state);
        return scope.call(FALLING_SUPPORT, () -> FallingBlock.isFree(state));
    }

    private boolean allowed(Entity e) {
        Class<?> type = e.getClass();
        if (type != Cow.class && type != Pig.class && type != Sheep.class && type != Chicken.class
                && type != ItemEntity.class && type != FallingBlockEntity.class && type != Villager.class
                && (type != ExperienceOrb.class || !engine.vanillaOrbs)) return false;
        if (e.isRemoved() || !e.isAlive() || !e.canUpdate() || e.isPassenger() || e.isVehicle()
                || e.isOnFire() || e.isFreezing() || e.isInLava() || e.isOnPortalCooldown()
                || ((EntityStateAccess) e).regionforge$inPortal()
                || !(e.getDeltaMovement().lengthSqr() < 4.0)) return false;
        // Nonliving actors do not depend on path, climb or jump redirects.
        if (e instanceof LivingEntity && !livingHooksReady(engine.stockModSet)) return false;
        if (e instanceof FallingBlockEntity falling) {
            var state = falling.getBlockState();
            return falling instanceof ProtectedFalling && state.getClass() == BlockState.class && stockGravity(state.getBlock())
                    && falling.blockData == null && falling.time < 500
                    && !((FallingStateAccess) falling).regionforge$hurtsEntities();
        }
        if (e.fallDistance > 2.0F) return false;
        if (e instanceof ExperienceOrb) return true;
        if (e instanceof Villager villager) return engine.settings.idleVillagers() && idle(villager);
        if (e instanceof ItemEntity drop) {
            // Forge starts ItemEntity.tick by calling the stack's onEntityItemUpdate.
            // A stock entity can carry a mod item, including a replacement of a
            // vanilla ID. Recheck at dispatch in case a prior visitor changed it.
            return drop instanceof ProtectedDrop && (long) drop.getAge() + 1 < drop.lifespan
                    && stockItem(drop.getItem());
        }
        var mob = (Animal) e;
        return !mob.isLeashed() && !mob.isInLove() && !mob.isBaby() && !mob.canPickUpLoot()
                && mob.getTarget() == null && mob.getLastHurtByMob() == null && mob.getActiveEffects().isEmpty()
                && mob.getHealth() > 0 && !mob.isSleeping() && (!(mob instanceof Chicken chicken) || chicken.eggTime > 1);
    }

    private static boolean idle(Villager v) {
        var profession = v.getVillagerData().getProfession();
        if ((profession != VillagerProfession.NONE && profession != VillagerProfession.NITWIT)
                || v.isTrading() || v.isBaby() || v.isSleeping() || v.isLeashed() || v.getTarget() != null
                || v.getLastHurtByMob() != null || !v.getActiveEffects().isEmpty()
                || ((VillagerStateAccess) v).regionforge$merchantTimer() > 0
                || ((VillagerStateAccess) v).regionforge$lastCustomer() != null) return false;
        var brain = v.getBrain();
        // At the beginning of the day the vanilla schedule still says REST.
        // An awake villager without a home can still run its bed search here.
        return (brain.isActive(Activity.IDLE) || brain.isActive(Activity.REST))
                && !brain.hasMemoryValue(MemoryModuleType.HOME)
                && !brain.hasMemoryValue(MemoryModuleType.JOB_SITE) && !brain.hasMemoryValue(MemoryModuleType.POTENTIAL_JOB_SITE)
                && !brain.hasMemoryValue(MemoryModuleType.MEETING_POINT) && !brain.hasMemoryValue(MemoryModuleType.LAST_SLEPT)
                && !brain.hasMemoryValue(MemoryModuleType.BREED_TARGET) && !brain.hasMemoryValue(MemoryModuleType.NEAREST_HOSTILE)
                && !brain.hasMemoryValue(MemoryModuleType.HURT_BY) && !brain.hasMemoryValue(MemoryModuleType.HEARD_BELL_TIME);
    }

    private void accept(Entity e) {
        if (e.level() == level && allowed(e)) {
            pending.add(e);
            eligible++;
        } else if (e.level() == level && e.getClass() == Villager.class && !e.isRemoved()
                && !e.isPassenger() && !e.isVehicle() && !((Villager) e).isTrading()
                && !((EntityStateAccess) e).regionforge$inPortal()) {
            // A village often interleaves a villager with every few animals.
            // Keep its local sequence, while POI, gossip, raids and profession
            // callbacks still execute under an exclusive level-owner lease.
            pending.add(e);
        } else {
            flush();
            visitor.accept(e);
        }
    }

    private void visit(Visit job) {
        var scope = LivePhase.scope();
        var e = job.entity();
        if (scope == null) { visitor.accept(e); return; }
        if (!job.region() || e.isRemoved() || e.level() != level || e.chunkPosition().toLong() != job.chunk() || !allowed(e)) {
            scope.ownerActor(ENTITY_TICK, () -> visitor.accept(e));
        } else visitor.accept(e);
    }

    private void dispatch(List<RegionPlan.Group<Visit>> lanes) {
        phase.run(lanes, this::visit);
        batches++;
        groups += lanes.size();
    }

    private void flush() {
        if (pending.isEmpty()) return;
        try {
            // A high fraction of exclusive visitors costs more handoffs than
            // the surrounding work can amortize. Keep that entire run serial.
            if (eligible < engine.settings.minEntities() || eligible * 8L < pending.size() * 7L) {
                pending.forEach(visitor);
                return;
            }
            int size = Math.max(8, engine.settings.cellChunks());
            var first = pending.get(0).chunkPosition();
            int cellX = Math.floorDiv(first.x, size), cellZ = Math.floorDiv(first.z, size);
            boolean separate = false;
            for (Entity e : pending) {
                var pos = e.chunkPosition();
                if (Math.abs(Math.floorDiv(pos.x, size) - cellX) > 1 ||
                        Math.abs(Math.floorDiv(pos.z, size) - cellZ) > 1) {
                    separate = true;
                    break;
                }
            }
            if (!separate) {
                pending.forEach(visitor);
                return;
            }
            var plan = new RegionPlan<Visit>(size);
            int villagers = 0;
            for (Entity e : pending) {
                var pos = e.chunkPosition();
                boolean villager = e instanceof Villager;
                if (villager) villagers++;
                boolean region = !villager || allowed(e);
                plan.add(pos.x, pos.z, e instanceof Animal || villager ? 4 : 1, new Visit(e, pos.toLong(), region));
            }
            var lanes = plan.seal();
            if (lanes.size() < 2 || lanes.stream().filter(group -> group.items().stream()
                    .anyMatch(Visit::region)).limit(2).count() < 2) {
                pending.forEach(visitor);
                return;
            }
            if (phase == null) phase = new LivePhase(engine, level, "entities", size);
            var tuner = engine.dispatch(level);
            if (tuner == null) dispatch(lanes);
            else {
                long weight = 0;
                for (var lane : lanes) weight += lane.weight();
                // The first lane is the heaviest. The serial arm preserves
                // original order, not the order of the regional plan.
                tuner.run(level.getGameTime(), pending.size(), lanes.size(), weight, lanes.get(0).weight(),
                        villagers, () -> dispatch(lanes), () -> pending.forEach(visitor));
            }
        } finally { pending.clear(); eligible = 0; }
    }
}

package dev.regionforge.runtime;

import dev.regionforge.RegionForge;
import dev.regionforge.core.Compatibility.Feature;
import dev.regionforge.core.OperationAudit;
import dev.regionforge.mixin.*;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraftforge.registries.ForgeRegistries;
import java.util.function.BiConsumer;
import static dev.regionforge.core.Compatibility.Feature.*;
import static dev.regionforge.core.OperationAudit.Route.*;

/** Observe existing calls, never probe a capability, open a container or load a chunk.
 * A registry ID identifies the object involved, not the author of an event listener. */
public final class OperationHooks {
    private OperationHooks() {}

    public interface TypedBlockEntity {
        BlockEntityType<?> regionforge$rawType();
        Object regionforge$lifetime();
    }

    private static String blockEntityId(BlockEntity entity) {
        return entity instanceof TypedBlockEntity raw
                ? id(ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(raw.regionforge$rawType())) : "";
    }

    private static String id(ResourceLocation key) {
        return key == null || key.getNamespace().length()+key.getPath().length() > 191 ? "" : key.toString();
    }

    // Do not call virtual methods of a modded state just to label a diagnostic.
    static String subject(Object value) {
        if (value == null) return "";
        if (value.getClass() == BlockState.class) value = ((BlockState) value).getBlock();
        if (value.getClass() == FluidState.class) value = ((FluidState) value).getType();
        if (value instanceof Block block) return id(ForgeRegistries.BLOCKS.getKey(block));
        if (value instanceof Fluid fluid) return id(ForgeRegistries.FLUIDS.getKey(fluid));
        if (value instanceof ItemStack stack && !stack.isEmpty()) return id(ForgeRegistries.ITEMS.getKey(stack.getItem()));
        return "";
    }

    private static boolean owner(Level world) {
        return ((LevelOwnerAccess) world).regionforge$getLevelThread() == Thread.currentThread();
    }

    private static String original(Engine engine, Feature feature) {
        return engine.compatibility.allows(feature) ? "original" : "mod-review";
    }

    public static void dimension(ServerLevel level) {
        var engine = RegionForge.engine();
        var audit = engine == null ? null : engine.operations.current();
        if (audit == null) return;
        boolean delegated = DimensionTicks.owner() == level && Thread.currentThread() != level.getServer().getRunningThread();
        audit.record(DIMENSIONS, "level-clock", !owner(level) ? UNEXPECTED : delegated ? DIMENSION : OWNER,
                delegated ? "dimension-worker" : original(engine, DIMENSIONS), id(level.dimension().location()));
    }

    public static void entity(ServerLevel level, Entity entity, LivePhase.Scope scope) {
        var engine = RegionForge.engine();
        var audit = engine == null ? null : engine.operations.current();
        if (audit == null) return;
        var route = scope != null && scope.owns(level) ? REGION : owner(level) ? OWNER : UNEXPECTED;
        audit.record(ENTITIES, "entity-tick", route, route == REGION ? "admitted" : original(engine, ENTITIES),
                entity instanceof EntityStateAccess raw ? id(ForgeRegistries.ENTITY_TYPES.getKey(raw.regionforge$rawType())) : "");
    }

    public static void ticker(Engine engine, ServerLevel level, TickingBlockEntity ticker, String reason) {
        var audit = engine.operations.current();
        if (audit == null) return;
        var scope = LivePhase.scope();
        var route = owner(level) ? OWNER
                : MachineBatch.forbiddenChunkLookup() || scope != null && scope.owns(level) ? REGION : UNEXPECTED;
        String subject = "";
        if (ticker instanceof WrapperAccess wrapper && wrapper.regionforge$delegate() instanceof BoundTickerAccess bound) {
            var entity = bound.regionforge$entity();
            subject = blockEntityId(entity);
            if (route == OWNER && !engine.stockModSet && engine.compatibility.allows(MACHINES))
                reason = "forge-ticker-owner";
        }
        audit.record(MACHINES, "block-entity-ticker", route, reason == null ? original(engine, MACHINES) : reason, subject);
    }

    static void queue(OperationAudit.Window audit, ServerLevel level, LevelTicks<?> ticks, String reason) {
        if (level == null || level.getClass() != ServerLevel.class) return;
        String kind = level.getBlockTicks() == ticks ? "queue-block" : level.getFluidTicks() == ticks ? "queue-fluid" : null;
        if (kind != null) audit.record(SCHEDULED, kind, owner(level) ? OWNER : UNEXPECTED,
                reason, id(level.dimension().location()));
    }

    public static <T> BiConsumer<BlockPos,T> scheduled(Engine engine, LevelTicks<T> ticks, BiConsumer<BlockPos,T> callback) {
        var audit = engine.operations.current();
        if (audit == null) return callback;
        var level = engine.tickLevel(ticks);
        if (level == null) return callback;
        return (pos,type) -> {
            var scope = LivePhase.scope();
            boolean region = scope != null && scope.owns(level);
            audit.record(SCHEDULED, type instanceof Fluid ? "dispatch-fluid" : "dispatch-block",
                    region ? REGION : owner(level) ? OWNER : UNEXPECTED,
                    region ? "admitted" : original(engine, SCHEDULED), subject(type));
            callback.accept(pos,type);
        };
    }

    public static void random(Level level, Object state) {
        var engine = RegionForge.engine();
        var audit = engine == null ? null : engine.operations.current();
        if (audit == null) return;
        var scope = LivePhase.scope();
        var route = scope != null && scope.owns(level) ? REGION : owner(level) ? OWNER : UNEXPECTED;
        audit.record(RANDOM, state instanceof FluidState ? "fluid" : "block", route,
                route == REGION ? "admitted" : original(engine, RANDOM), subject(state));
    }

    public static void cooking(Engine engine, ServerLevel world, Feature feature, BlockEntity entity) {
        var audit = engine.operations.current();
        if (audit == null) return;
        var route = owner(world) ? OWNER : engine.stockModSet && MachineBatch.forbiddenChunkLookup() ? REGION : UNEXPECTED;
        audit.record(feature, "original-tick", route, route == REGION ? "counter" : original(engine, feature),
                blockEntityId(entity));
    }

    public static void move(Level level, LivePhase.Scope scope, boolean moved) {
        var engine = RegionForge.engine();
        var audit = engine == null ? null : engine.operations.current();
        if (audit == null || !(level instanceof ServerLevel)) return;
        var route = owner(level) ? OWNER
                : engine.stockModSet && scope != null && scope.owns(level) ? REGION : UNEXPECTED;
        audit.record(HOPPERS, moved ? "move" : "no-move", route, route == REGION ? "barrel-route"
                : !engine.stockModSet ? "forge-inventory-owner" : "original", "minecraft:hopper");
    }

    static void clock(Engine engine, ServerLevel world, Feature feature, BlockEntity entity) {
        var audit = engine.operations.current();
        if (audit != null) audit.record(feature, "clock-step", owner(world) ? CLOCK_APPLIED : UNEXPECTED,
                "validated", blockEntityId(entity));
    }
}

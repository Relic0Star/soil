package dev.regionforge.runtime;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.regionforge.RegionForge;
import dev.regionforge.core.Compatibility.Feature;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraftforge.fml.ModList;
import java.util.*;
import static dev.regionforge.core.Compatibility.Feature.*;

/** Operator diagnostics. Never compute grants from the explanation or inspect JARs here. */
public final class CompatibilityCommand {
    private static final int PAGE = 8;
    private CompatibilityCommand() {}

    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        var explain = Commands.literal("explain");
        for (var f : Feature.values()) explain.then(paged(f.key, f));
        return Commands.literal("compat")
                .executes(c -> show(c.getSource(), "summary", null, 1))
                .then(OperationCommand.command())
                .then(paged("detail", null)).then(paged("report", null)).then(explain)
                .then(Commands.literal("conflicts").executes(c -> show(c.getSource(), "conflicts", null, 1)));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> paged(String key, Feature feature) {
        return Commands.literal(key).executes(c -> show(c.getSource(), key, feature, 1))
                .then(Commands.argument("page", IntegerArgumentType.integer(1))
                        .executes(c -> show(c.getSource(), key, feature, IntegerArgumentType.getInteger(c,"page"))));
    }

    private static void send(CommandSourceStack source, String line) {
        source.sendSuccess(() -> Component.literal(line), false);
    }

    private static int show(CommandSourceStack source, String key, Feature selected, int page) {
        var e = RegionForge.engine();
        if (e == null || !e.belongsTo(source.getServer())
                || Thread.currentThread() != source.getServer().getRunningThread()) return 0;
        var policy = e.compatibility;
        if (key.equals("summary")) {
            send(source, e.hookStatus);
            for (String line : policy.explain()) send(source, line);
            return 1;
        }
        var conflicts = conflicts(e);
        boolean json = key.equals("report");
        if (key.equals("conflicts")) {
            send(source, "compat conflicts=" + conflicts.size() + " (missing runtime hooks, origin unknown)");
            for (var conflict : conflicts) conflict.print(source, false);
            return 1;
        }

        var ids = selected == null ? policy.inventory().keySet() : policy.blocked(selected);
        int pages = Math.max(1, (ids.size() + PAGE - 1) / PAGE);
        if (page > pages) {
            source.sendFailure(Component.literal("compat page out of range (1.." + pages + ")"));
            return 0;
        }
        var g = e.gates(source.getLevel());
        String dimension = source.getLevel().dimension().location().toString();
        if (json) {
            var row = row("compat");
            row.addProperty("schema", 1);
            row.addProperty("mode", g.mode());
            row.addProperty("profile", policy.profile());
            row.addProperty("dimension", dimension);
            row.addProperty("dimensionGuard", g.dimensionGuard());
            row.addProperty("liveGuard", g.liveGuard());
            row.addProperty("parallelReads", e.parallelReads());
            row.addProperty("vanillaEligibleAtStartup", g.vanillaEligibleAtStartup());
            row.addProperty("randomTickSpeed", g.randomTickSpeed());
            row.addProperty("conflicts", conflicts.size());
            row.addProperty("entries", ids.size());
            row.addProperty("page", page);
            row.addProperty("pages", pages);
            row.addProperty("nextPage", page < pages ? page + 1 : 0);
            send(source, row.toString());
        } else {
            send(source, "compat profile=" + policy.profile() + " mode=" + g.mode() + " dimension=" + dimension
                    + " lastDimensionGuard=" + g.dimensionGuard() + " liveGuard=" + g.liveGuard()
                    + " conflicts=" + conflicts.size() + " page=" + page + "/" + pages + " entries=" + ids.size()
                    + " (eligible does not imply an active batch)");
        }
        if (page == 1 || selected != null) {
            for (var f : Feature.values()) if (selected == null || f == selected)
                feature(source, json, e, g, f, conflicts);
            if (json) for (var conflict : conflicts) conflict.print(source, true);
        }
        for (String id : ids.stream().skip((long)(page-1)*PAGE).limit(PAGE).toList()) mod(source, json, e, id);
        return 1;
    }

    private static void feature(CommandSourceStack source, boolean json, Engine e, Engine.Gates g, Feature f,
                                List<Conflict> conflicts) {
        var blocked = e.compatibility.blocked(f);
        var sample = blocked.stream().limit(12).toList();
        var reasons = reasons(e, g, f);
        var limits = conflicts.stream().filter(c -> c.feature == f).map(Conflict::hook).toList();
        String state = !g.eligible().contains(f) ? "blocked" : limits.isEmpty() ? "eligible" : "limited";
        String queueGuard = f == SCHEDULED ? e.unpreparedQueueGuard() : null;
        if (!json) {
            send(source, "feature=" + f.key + " state=" + state + " reasons=" + reasons + " limitations=" + limits
                    + " blockedCount=" + blocked.size() + " blockedBy=" + sample
                    + (queueGuard == null ? "" : " unpreparedQueueGuard=" + queueGuard));
            return;
        }
        var row = row("compat_feature");
        row.addProperty("feature", f.key);
        row.addProperty("state", state);
        row.addProperty("reviewClear", blocked.isEmpty());
        row.addProperty("blockedCount", blocked.size());
        row.add("blockedBy", array(sample));
        row.add("reasons", array(reasons));
        row.add("limitations", array(limits));
        if (queueGuard != null) row.addProperty("unpreparedQueueGuard", queueGuard);
        send(source, row.toString());
    }

    // The engine's real predicates decide eligibility. Explain only gates that are closed.
    private static List<String> reasons(Engine e, Engine.Gates g, Feature f) {
        if (g.eligible().contains(f)) return List.of();
        var reasons = new ArrayList<String>();
        var s = e.settings;
        if (!e.compatibility.allows(f)) reasons.add("mod-review");
        if (!g.mode().equals("auto")) reasons.add("mode-" + g.mode());
        if (!s.enabled()) reasons.add("enabled=false");
        if (f == DIMENSIONS) {
            if (!s.parallelWorlds()) reasons.add("parallel-dimensions=off");
            if (!Set.of("off","parallel","disabled","unreviewed-mods").contains(g.dimensionGuard()))
                reasons.add(g.dimensionGuard());
        } else {
            if (e.regions.width() < 2) reasons.add("single-worker");
            if (g.profiling()) reasons.add("profiling");
            if (f == ENTITIES || f == SCHEDULED || f == RANDOM || f == HOPPERS) {
                if (Set.of("command-blocks","scoreboard-teams","scoreboard-criteria","profiling").contains(g.liveGuard())
                        && !reasons.contains(g.liveGuard())) reasons.add(g.liveGuard());
            }
            if (f == ENTITIES && !ActorTicks.hooksReady()) reasons.add("entity-hooks");
            if (f == ENTITIES && !s.entityTicks()) reasons.add("entity-ticks=false");
            if (f == SCHEDULED && !s.scheduledTicks()) reasons.add("scheduled-ticks=false");
            if (f == SCHEDULED && !s.scheduledCallbacks()) reasons.add("parallel-scheduled-callbacks=false");
            if (f == RANDOM && !s.randomTicks()) reasons.add("parallel-random-ticks=false");
            if (f == RANDOM && g.randomTickSpeed() <= 0) reasons.add("randomTickSpeed=" + g.randomTickSpeed());
            if ((f == MACHINES || f == HOPPERS || f == FURNACES || f == CAMPFIRES) && !s.machineTicks())
                reasons.add("machine-ticks=false");
            if (f == HOPPERS && !s.hopperTransfers()) reasons.add("hopper-transfers=false");
            if (f == HOPPERS && !e.compatibility.allows(MACHINES)) reasons.add("requires-machines");
            if (f == MACHINES && !e.stockModSet) reasons.add("forge-ticker-owner");
            if (f == HOPPERS && !e.stockModSet) reasons.add("forge-inventory-owner");
            if ((f == FURNACES || f == CAMPFIRES) && !s.independentTasks()) reasons.add("independent-tasks=false");
            if (f == FURNACES && !s.independentFurnaces()) reasons.add("independent-furnaces=false");
            if (f == CAMPFIRES && !s.campfireClocks()) reasons.add("independent-campfires=false");
        }
        if (reasons.isEmpty()) reasons.add("world-guard");
        return reasons;
    }

    private static void mod(CommandSourceStack source, boolean json, Engine e, String id) {
        var blocked = new ArrayList<String>();
        var reviewed = new ArrayList<String>();
        for (var f : Feature.values()) {
            if (e.compatibility.blocked(f).contains(id)) blocked.add(f.key);
            if (e.settings.review().approved().getOrDefault(f, Set.of()).contains(id)) reviewed.add(f.key);
        }
        var version = ModList.get().getModContainerById(id).map(m -> m.getModInfo().getVersion().toString()).orElse("");
        var binary = e.compatibility.inventory().get(id);
        boolean trusted = e.settings.trustedMods().contains(id);
        if (!json) {
            send(source, "mod=" + id + " version=" + version + " binary=" + binary
                    + " legacyTrusted=" + trusted + " reviewed=" + reviewed + " blocked=" + blocked);
            return;
        }
        var row = row("compat_mod");
        row.addProperty("id", id);
        row.addProperty("version", version);
        row.addProperty("binary", binary);
        row.addProperty("legacyTrusted", trusted);
        row.add("reviewed", array(reviewed));
        row.add("blocked", array(blocked));
        send(source, row.toString());
    }

    private record Conflict(String hook, String mixin, Feature feature, String fallback) {
        void print(CommandSourceStack source, boolean json) {
            String affected = feature == null ? "chunk-reads" : feature.key;
            if (!json) {
                send(source, "hook=" + hook + " mixin=" + mixin + " affected=" + affected + " fallback=" + fallback);
                return;
            }
            var row = row("compat_conflict");
            row.addProperty("hook", hook);
            row.addProperty("mixin", mixin);
            row.addProperty("affected", affected);
            row.addProperty("fallback", fallback);
            send(source, row.toString());
        }
    }

    private static List<Conflict> conflicts(Engine e) {
        var out = new ArrayList<Conflict>();
        if (!ActorTicks.ProtectedBody.class.isAssignableFrom(Entity.class))
            out.add(new Conflict("body", "ActorEntityMixin", ENTITIES, "owner-all-entities"));
        if (!ActorTicks.ProtectedMotion.class.isAssignableFrom(Entity.class))
            out.add(new Conflict("motion", "ActorMotionMixin", ENTITIES, "owner-all-entities"));
        if (!ActorTicks.ProtectedCollision.class.isAssignableFrom(BlockCollisions.class))
            out.add(new Conflict("collision", "ActorCollisionMixin", ENTITIES, "owner-all-entities"));
        if (!ActorTicks.ProtectedPassengers.class.isAssignableFrom(ServerLevel.class))
            out.add(new Conflict("passengers", "ActorWorldMixin", ENTITIES, "owner-all-entities"));
        if (!ActorTicks.ProtectedTravel.class.isAssignableFrom(LivingEntity.class))
            out.add(new Conflict("travel", "ActorTravelMixin", ENTITIES, "owner-all-entities"));
        if (!ActorTicks.dropHooksReady()) out.add(new Conflict("drop", "ItemMergeMixin", ENTITIES, "owner-items"));
        if (!ActorTicks.pathHooksReady(e.stockModSet))
            out.add(new Conflict("path", "ActorPathMixin", ENTITIES, "owner-living"));
        if (!ActorTicks.ProtectedClimb.class.isAssignableFrom(LivingEntity.class))
            out.add(new Conflict("climb", "ActorTravelMixin", ENTITIES, "owner-living"));
        if (!ActorTicks.ProtectedJump.class.isAssignableFrom(Entity.class))
            out.add(new Conflict("jump", "ActorMotionMixin", ENTITIES, "owner-living"));
        if (!ActorTicks.ProtectedFalling.class.isAssignableFrom(FallingBlockEntity.class))
            out.add(new Conflict("falling", "FallingPacketMixin", ENTITIES, "owner-falling"));
        if (!ScheduledCallbacks.ProtectedGravity.class.isAssignableFrom(FallingBlock.class))
            out.add(new Conflict("gravity", "GravityTickMixin", SCHEDULED, "owner-gravity"));
        if (!ChunkReads.workerHookReady()) out.add(new Conflict("read-worker", "ReadMixin", null, "original-read"));
        if (!ChunkReads.storageHookReady()) out.add(new Conflict("read-storage", "RegionStorageAccess", null, "original-read"));
        return out;
    }

    private static JsonObject row(String type) {
        var row = new JsonObject();
        row.addProperty("type", type);
        return row;
    }

    private static JsonArray array(Collection<String> values) {
        var result = new JsonArray();
        for (String value : values) result.add(value);
        return result;
    }
}

package dev.regionforge.runtime;

import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.regionforge.RegionForge;
import dev.regionforge.core.Compatibility.Feature;
import dev.regionforge.core.OperationAudit;
import dev.regionforge.core.OperationAudit.Route;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

/** Current gates refer to the command world. Observations cover all level owners. */
final class OperationCommand {
    private static final int PAGE = 8;
    private OperationCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        var root = Commands.literal("activity").executes(c -> show(c.getSource(), "show", 1));
        for (var action : new String[]{"start", "stop", "clear"})
            root.then(Commands.literal(action).requires(s -> s.hasPermission(4))
                    .executes(c -> show(c.getSource(), action, 1)));
        for (var format : new String[]{"show", "json"})
            root.then(Commands.literal(format).executes(c -> show(c.getSource(), format, 1))
                    .then(Commands.argument("page", IntegerArgumentType.integer(1)).executes(c ->
                            show(c.getSource(), format, IntegerArgumentType.getInteger(c,"page")))));
        return root;
    }

    private static void send(CommandSourceStack source, String line) {
        source.sendSuccess(() -> Component.literal(line), false);
    }

    private static int show(CommandSourceStack source, String action, int page) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.belongsTo(source.getServer())
                || Thread.currentThread() != source.getServer().getRunningThread()) return 0;
        var audit = engine.operations;
        switch (action) {
            case "start" -> audit.start();
            case "stop" -> audit.stop();
            case "clear" -> audit.clear();
        }
        var view = audit.snapshot();
        int size = view.rows().size(), pages = Math.max(1, (size + PAGE - 1) / PAGE);
        if (page > pages) {
            source.sendFailure(Component.literal("compat activity page out of range (1.." + pages + ")"));
            return 0;
        }
        boolean json = action.equals("json");
        var dimension = source.getLevel().dimension().location().toString();
        if (json) {
            var head = new JsonObject();
            head.addProperty("type", "compat_activity");
            head.addProperty("schema", 1);
            head.addProperty("scope", "server");
            head.addProperty("gateDimension", dimension);
            head.addProperty("recording", view.recording());
            head.addProperty("startedMs", view.startedMs());
            head.addProperty("elapsedMs", view.elapsedMs());
            head.addProperty("dropped", view.dropped());
            head.addProperty("entries", size);
            head.addProperty("maxEntries", OperationAudit.MAX_KEYS);
            head.addProperty("page", page);
            head.addProperty("pages", pages);
            head.addProperty("nextPage", page < pages ? page+1 : 0);
            send(source, head.toString());
        } else {
            send(source, "compat activity recording=" + view.recording() + " elapsedMs=" + view.elapsedMs()
                    + " scope=server gateDimension=" + dimension + " entries=" + size + " dropped=" + view.dropped()
                    + " page=" + page + "/" + pages);
        }
        if (page == 1) {
            var g = engine.gates(source.getLevel());
            for (var feature : Feature.values()) {
                boolean eligible = g.eligible().contains(feature);
                long[] counts = new long[Route.values().length];
                long failures = 0, nanos = 0;
                for (var r : view.rows()) if (r.key().feature() == feature) {
                    counts[r.key().route().ordinal()] += r.count();
                    failures += r.failures();
                    nanos += r.nanos();
                }
                var row = new JsonObject();
                row.addProperty("type", "compat_activity_feature");
                row.addProperty("feature", feature.key);
                row.addProperty("eligibleNow", eligible);
                row.addProperty("region", counts[Route.REGION.ordinal()]);
                row.addProperty("dimension", counts[Route.DIMENSION.ordinal()]);
                row.addProperty("clockApplied", counts[Route.CLOCK_APPLIED.ordinal()]);
                row.addProperty("owner", counts[Route.OWNER.ordinal()]);
                row.addProperty("handoff", counts[Route.HANDOFF.ordinal()]);
                row.addProperty("unexpected", counts[Route.UNEXPECTED.ordinal()]);
                row.addProperty("failures", failures);
                row.addProperty("handoffNanos", nanos);
                send(source, json ? row.toString() : feature.key + " eligibleNow=" + eligible
                        + " region=" + counts[Route.REGION.ordinal()] + " dimension=" + counts[Route.DIMENSION.ordinal()]
                        + " clockApplied=" + counts[Route.CLOCK_APPLIED.ordinal()] + " owner=" + counts[Route.OWNER.ordinal()]
                        + " handoff=" + counts[Route.HANDOFF.ordinal()] + " unexpected=" + counts[Route.UNEXPECTED.ordinal()]
                        + " failures=" + failures + " handoffNanos=" + nanos);
            }
        }
        for (var r : view.rows().subList((page-1)*PAGE, Math.min(page*PAGE, size))) {
            var k = r.key();
            if (!json) {
                send(source, k.feature().key + " " + k.operation() + " " + k.route() + " reason=" + k.reason()
                        + (k.subject().isEmpty() ? "" : " subject=" + k.subject()) + " count=" + r.count()
                        + " failures=" + r.failures() + " nanos=" + r.nanos());
                continue;
            }
            var row = new JsonObject();
            row.addProperty("type", "compat_operation");
            row.addProperty("feature", k.feature().key);
            row.addProperty("operation", k.operation());
            row.addProperty("route", k.route().name());
            row.addProperty("reason", k.reason());
            row.addProperty("subject", k.subject());
            row.addProperty("count", r.count());
            row.addProperty("failures", r.failures());
            row.addProperty("nanos", r.nanos());
            send(source, row.toString());
        }
        return 1;
    }
}

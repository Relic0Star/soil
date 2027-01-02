package dev.regionforge.runtime;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.regionforge.RegionForge;
import dev.regionforge.core.HandoffTrace;
import dev.regionforge.core.HandoffTrace.Event;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

/** Formatting is confined to a bounded page on the command thread. */
public final class HandoffCommand {
    private static final int PAGE = 32;
    private HandoffCommand() {}

    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("handoffs")
                .executes(c -> report(c.getSource(), "status", 0, false, 0))
                .then(Commands.literal("start").requires(s -> s.hasPermission(4))
                        .then(Commands.argument("capacity", IntegerArgumentType.integer(1,HandoffTrace.MAX_CAPACITY))
                                .executes(c -> report(c.getSource(), "start",
                                        IntegerArgumentType.getInteger(c,"capacity"), false, 0))))
                .then(Commands.literal("stop").requires(s -> s.hasPermission(4))
                        .executes(c -> report(c.getSource(), "stop", 0, false, 0)))
                .then(Commands.literal("clear").requires(s -> s.hasPermission(4))
                        .executes(c -> report(c.getSource(), "clear", 0, false, 0)))
                .then(Commands.literal("show")
                        .executes(c -> report(c.getSource(), "show", 10, false, Long.MAX_VALUE))
                        .then(Commands.argument("limit",IntegerArgumentType.integer(1,PAGE))
                                .executes(c -> report(c.getSource(), "show",
                                        IntegerArgumentType.getInteger(c,"limit"), false, Long.MAX_VALUE))
                                .then(before(false))
                                .then(Commands.literal("json")
                                        .executes(c -> report(c.getSource(), "show",
                                                IntegerArgumentType.getInteger(c,"limit"), true, Long.MAX_VALUE))
                                        .then(before(true)))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> before(boolean json) {
        return Commands.literal("before")
                .then(Commands.argument("sequence",LongArgumentType.longArg(1))
                        .executes(c -> report(c.getSource(), "show", IntegerArgumentType.getInteger(c,"limit"),
                                json, LongArgumentType.getLong(c,"sequence"))));
    }

    private static int report(CommandSourceStack source, String action, int count, boolean json, long before) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.belongsTo(source.getServer())
                || Thread.currentThread() != source.getServer().getRunningThread()) return 0;
        var trace = engine.handoffs;
        switch (action) {
            case "start" -> trace.start(count);
            case "stop" -> trace.stop();
            case "clear" -> trace.clear();
        }
        var view = trace.snapshot();
        var page = view.events().stream().filter(e -> e.sequence() < before).limit(count+1).toList();
        int size = Math.min(count,page.size());
        long next = size > 0 && page.size() > size ? page.get(size-1).sequence() : 0;
        String header = header(view, size, next, json);
        source.sendSuccess(() -> Component.literal(header),false);
        for (int i=0; i<size; i++) {
            Event event = page.get(i);
            source.sendSuccess(() -> Component.literal(json ? json(event) : text(event)),false);
        }
        return 1;
    }

    private static String header(HandoffTrace.Snapshot view, int size, long next, boolean json) {
        if (!json) return "handoffs recording=" + view.recording() + " capacity=" + view.capacity()
                + " total=" + view.total() + " retained=" + view.events().size()
                + " overwritten=" + view.overwritten() + " unavailable=" + view.unavailable()
                + " returned=" + size + " nextBefore=" + next;
        var row = new JsonObject();
        row.addProperty("type","handoffs");
        row.addProperty("schema",1);
        row.addProperty("recording",view.recording());
        row.addProperty("capacity",view.capacity());
        row.addProperty("total",view.total());
        row.addProperty("retained",view.events().size());
        row.addProperty("overwritten",view.overwritten());
        row.addProperty("unavailable",view.unavailable());
        row.addProperty("returned",size);
        row.addProperty("nextBefore",next);
        return row.toString();
    }

    private static String text(Event e) {
        var r = e.region();
        return "handoff #" + e.sequence() + " timestampMs=" + e.timestampMs() + " " + r.dimension()
                + " " + r.phase() + " root=[" + r.rootX() + "," + r.rootZ() + "] cellChunks=" + r.cellChunks()
                + " " + e.operation() + " reason=" + e.operation().reason
                + " " + new JsonPrimitive(e.sourceThread()) + "#" + e.sourceId()
                + " -> " + new JsonPrimitive(e.targetThread()) + "#" + e.targetId()
                + " queueUs=" + e.queueNanos()/1e3 + " executionUs=" + e.executionNanos()/1e3
                + " resumeUs=" + e.resumeNanos()/1e3 + " totalUs=" + e.totalNanos()/1e3
                + " " + (e.success() ? "SUCCESS" : "FAILURE");
    }

    private static String json(Event e) {
        var row = new JsonObject();
        var r = e.region();
        var root = new JsonArray();
        root.add(r.rootX());
        root.add(r.rootZ());
        row.addProperty("type","handoff");
        row.addProperty("sequence",e.sequence());
        row.addProperty("timestampMs",e.timestampMs());
        row.addProperty("dimension",r.dimension());
        row.addProperty("phase",r.phase());
        row.add("region",root);
        row.addProperty("cellChunks",r.cellChunks());
        row.addProperty("operation",e.operation().name());
        row.addProperty("reason",e.operation().reason.name());
        row.addProperty("sourceThread",e.sourceThread());
        row.addProperty("sourceId",e.sourceId());
        row.addProperty("targetThread",e.targetThread());
        row.addProperty("targetId",e.targetId());
        row.addProperty("queueUs",e.queueNanos()/1e3);
        row.addProperty("executionUs",e.executionNanos()/1e3);
        row.addProperty("totalUs",e.totalNanos()/1e3);
        row.addProperty("outcome",e.success() ? "SUCCESS" : "FAILURE");
        row.addProperty("resumeUs",e.resumeNanos()/1e3);
        return row.toString();
    }
}

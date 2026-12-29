package dev.regionforge.runtime;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.regionforge.RegionForge;
import dev.regionforge.core.ArrivalHolds;
import dev.regionforge.core.ChunkWarmup;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

import java.util.Comparator;

/**
 * Opt-in, owner-thread preparation. A private transient ticket cannot overwrite
 * a player's load, an operator's /forceload or another mod's ticket. No command
 * here teleports an entity, changes the spawn or waits for terrain generation.
 */
public final class DestinationPrep {
    // FULL - 2 requests the entity-ticking centre required by /execute if loaded.
    private static final int RADIUS = 2;
    private static final TicketType<ChunkPos> TYPE = TicketType.create("regionforge_prepare",
            Comparator.comparingLong((ChunkPos p) -> p.toLong()), ChunkWarmup.TICKET_TIMEOUT);
    private static final TicketType<ChunkPos> ARRIVAL = TicketType.create("regionforge_arrival",
            Comparator.comparingLong((ChunkPos p) -> p.toLong()), ArrivalHolds.TICKET_TIMEOUT);
    private record Target(ServerLevel level, ChunkPos pos) {}
    private final MinecraftServer server;
    private final ChunkWarmup<Target> queue;
    private final ArrivalHolds<Target> arrivals;
    private boolean enabled;

    DestinationPrep(MinecraftServer server, boolean enabled) {
        this.server = server;
        this.enabled = enabled;
        queue = new ChunkWarmup<>(new ChunkWarmup.Driver<>() {
            @Override public boolean valid(Target key) { return live(key); }
            @Override public void acquire(Target key) {
                key.level.getChunkSource().addRegionTicket(TYPE,key.pos,RADIUS,key.pos);
            }
            @Override public boolean ready(Target key) {
                var chunk = key.level.getChunkSource().getChunkNow(key.pos.x,key.pos.z);
                return chunk != null && chunk.getFullStatus() == FullChunkStatus.ENTITY_TICKING
                        && key.level.areEntitiesLoaded(key.pos.toLong());
            }
            @Override public void release(Target key) {
                key.level.getChunkSource().removeRegionTicket(TYPE,key.pos,RADIUS,key.pos);
            }
            @Override public void failure(Target key, RuntimeException error) {
                RegionForge.LOG.warn("[RegionForge] Preparation failed for {} {}",key.level.dimension().location(),key.pos,error);
            }
        });
        arrivals = new ArrivalHolds<>(new ArrivalHolds.Driver<>() {
            @Override public boolean eligible(Target key) {
                return !queue.isReady(key) && live(key);
            }
            @Override public void acquire(Target key) {
                key.level.getChunkSource().addRegionTicket(ARRIVAL,key.pos,1,key.pos);
            }
            @Override public void release(Target key) {
                key.level.getChunkSource().removeRegionTicket(ARRIVAL,key.pos,1,key.pos);
            }
            @Override public void failure(Target key,RuntimeException error) {
                RegionForge.LOG.warn("[RegionForge] Disabled arrival holds after a ticket failure in {} {}",
                        key.level.dimension().location(),key.pos,error);
            }
        });
    }

    private boolean live(Target target) {
        var level = target.level;
        if (server.getLevel(level.dimension()) != level) return false;
        var border = level.getWorldBorder();
        int x = target.pos.getMinBlockX(), z = target.pos.getMinBlockZ();
        return border.isWithinBounds(x + 0.5,z + 0.5) && border.isWithinBounds(x + 15.5,z + 15.5);
    }

    void tick() { arrivals.tick(); queue.tick(); }
    void arriving(ServerLevel level, ChunkPos pos) { arrivals.observe(new Target(level,pos)); }
    void clearArrivals() { arrivals.reset(); }
    boolean arrivalsHealthy() { return arrivals.healthy(); }
    String arrivalsStatus() { return arrivals.snapshot().describe(); }
    void setEnabled(boolean value) {
        enabled = value;
        if (!enabled) queue.reset();
    }
    void close() { enabled = false; arrivals.close(); queue.close(); }

    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        var root = Commands.literal("prepare").requires(source -> source.hasPermission(4))
                .executes(ctx -> execute(ctx.getSource(),"status",0,0))
                .then(Commands.literal("status").executes(ctx -> execute(ctx.getSource(),"status",0,0)))
                .then(Commands.literal("clear").executes(ctx -> execute(ctx.getSource(),"clear",0,0)));
        for (String action : new String[]{"add","check"}) {
            root.then(Commands.literal(action)
                    .then(Commands.argument("x",IntegerArgumentType.integer(-30000000,29999999))
                    .then(Commands.argument("z",IntegerArgumentType.integer(-30000000,29999999))
                    .executes(ctx -> execute(ctx.getSource(),action,IntegerArgumentType.getInteger(ctx,"x"),
                            IntegerArgumentType.getInteger(ctx,"z"))))));
        }
        return root;
    }

    private static int execute(CommandSourceStack source, String action, int x, int z) {
        var engine = RegionForge.engine();
        if (engine == null || !engine.belongsTo(source.getServer())
                || Thread.currentThread() != source.getServer().getRunningThread()) return 0;
        return engine.destinations.apply(source,action,x,z);
    }
    private int apply(CommandSourceStack source, String action, int x, int z) {
        if (action.equals("status")) {
            var snapshot = queue.snapshot();
            source.sendSuccess(() -> Component.literal(snapshot.describe() + " enabled=" + enabled),false);
            return 1;
        }
        if (action.equals("clear")) {
            int changed = queue.clear();
            source.sendSuccess(() -> Component.literal("prepare cleared=" + changed + " graceTicks=" + ChunkWarmup.GRACE),false);
            return changed;
        }
        if (!enabled) {
            source.sendFailure(Component.literal("RegionForge preparation is disabled."));
            return 0;
        }
        var target = new Target(source.getLevel(),new ChunkPos(x >> 4,z >> 4));
        if (!live(target)) {
            source.sendFailure(Component.literal("Preparation requires an active dimension and a chunk inside the world border."));
            return 0;
        }
        String where = " dimension=" + target.level.dimension().location() + " chunk=" + target.pos.x + "," + target.pos.z;
        if (action.equals("check")) {
            boolean ready = queue.isReady(target);
            source.sendSuccess(() -> Component.literal("prepare ready=" + ready + where),false);
            return ready ? 1 : 0;
        }
        var result = queue.add(target);
        if (result == ChunkWarmup.Result.QUEUED || result == ChunkWarmup.Result.DUPLICATE) {
            source.sendSuccess(() -> Component.literal("prepare " + result + where),false);
            return result == ChunkWarmup.Result.QUEUED ? 1 : 0;
        }
        source.sendFailure(Component.literal("Preparation rejected: " + result + where));
        return 0;
    }
}

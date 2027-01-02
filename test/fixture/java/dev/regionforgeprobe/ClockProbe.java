package dev.regionforgeprobe;

import dev.regionforge.api.*;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Test-only controlled stall. No blocking command or hook exists in the product. */
final class ClockProbe {
    private CountDownLatch release;
    private final Map<String, String> outcomes = new TreeMap<>();
    private final AtomicInteger steps = new AtomicInteger();
    private final Set<String> threads = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean wrongOwner = new AtomicBoolean();
    private ItemEntity token;
    private long started;

    ClockProbe() { MinecraftForge.EVENT_BUS.addListener(this::commands); }
    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfclock").requires(src -> src.hasPermission(4))
                .then(Commands.literal("arm").executes(ctx -> arm(ctx.getSource().getServer())))
                .then(Commands.literal("jobs").executes(ctx -> jobs(ctx.getSource().getServer())))
                .then(Commands.literal("shift").executes(ctx -> {
                    token.setPos(390.5, 82, 390.5);
                    return 1;
                }))
                .then(Commands.literal("split").executes(ctx -> {
                    for (var entity : ctx.getSource().getServer().overworld().getAllEntities()) {
                        if (entity.getTags().contains("rf_split")) {
                            entity.setPos(-362.5, 79, -370.5);
                            System.out.println("RF_CLOCK_SPLIT");
                            return 1;
                        }
                    }
                    return 0;
                }))
                .then(Commands.literal("report").executes(ctx -> report(ctx.getSource().getServer())))
                .then(Commands.literal("release").executes(ctx -> {
                    release.countDown();
                    return 1;
                })));
    }
    private void observe(String name, RegionTask ticket) {
        var owner = Thread.currentThread();
        ticket.result().whenComplete((result, ex) -> {
            if (Thread.currentThread() != owner) wrongOwner.set(true);
            outcomes.put(name, ex == null ? result.name() : "FAILED");
        });
    }

    private void expectFault(String name, Class<? extends Error> kind, RegionTask ticket) {
        var owner=Thread.currentThread();
        ticket.result().whenComplete((result, ex) -> {
            if (Thread.currentThread()!=owner) wrongOwner.set(true);
            if (ex instanceof CompletionException wrapped) ex=wrapped.getCause();
            outcomes.put(name, kind.isInstance(ex) ? "ISOLATED" : "WRONG");
        });
    }

    private int arm(MinecraftServer server) {
        if (release != null && release.getCount() != 0) throw new IllegalStateException("Already held");
        outcomes.clear();
        threads.clear();
        steps.set(0);
        started = server.overworld().getGameTime();
        CountDownLatch latch = release = new CountDownLatch(1);
        var owner = Thread.currentThread();
        observe("slow", RegionScheduler.submitIndependent(server, Level.OVERWORLD, -24, -24, world -> {
            if (Thread.currentThread() != owner) wrongOwner.set(true);
            return 17;
        }, n -> {
            threads.add(Thread.currentThread().getName());
            System.out.println("RF_CLOCK_HELD " + Thread.currentThread().getName());
            try {
                if (!latch.await(12,TimeUnit.SECONDS)) throw new IllegalStateException("Control channel stalled");
            } catch (InterruptedException e) { throw new IllegalStateException(e); }
            return n + 1;
        }, (world, n) -> {
            if (n != 18 || Thread.currentThread()!=owner) wrongOwner.set(true);
            world.setBlockAndUpdate(new BlockPos(-382, 85, -382), Blocks.DIAMOND_BLOCK.defaultBlockState());
        }));
        return 1;
    }

    private int jobs(MinecraftServer server) {
        // Throw from actual mod API callbacks. The succeeding work shares
        // the drain and must still deliver a result on the server thread.
        expectFault("clockCapture", AssertionError.class, RegionScheduler.submitIndependent(server,
                Level.OVERWORLD, 24, 24, level -> { throw new AssertionError("capture"); }, n -> n, (level,n) -> {}));
        expectFault("clockCommit", NoClassDefFoundError.class, RegionScheduler.submitIndependent(server,
                Level.OVERWORLD, 24, 24, level -> 2, n -> n, (level,n) -> { throw new NoClassDefFoundError("fixture"); }));
        expectFault("mailCapture", NoClassDefFoundError.class, RegionScheduler.submit(server,
                Level.OVERWORLD, 24, 24, level -> { throw new NoClassDefFoundError("fixture"); }, n -> n, (level,n) -> {}));
        expectFault("mailCompute", AssertionError.class, RegionScheduler.submit(server,
                Level.OVERWORLD, -24, 24, level -> 1, n -> { throw new AssertionError("compute"); }, (level,n) -> {}));
        expectFault("mailCommit", AssertionError.class, RegionScheduler.submit(server,
                Level.OVERWORLD, 24, -24, level -> 1, n -> n, (level,n) -> { throw new AssertionError("commit"); }));
        observe("mailNext", RegionScheduler.submit(server, Level.OVERWORLD, 24, 24, level -> 1,
                n -> n+1, (level,n) -> { if (n!=2) throw new AssertionError("bad result"); }));
        var owner = Thread.currentThread();
        observe("far", RegionScheduler.simulate(server, Level.OVERWORLD, 24, 24, 8,
                world -> 0, n -> {
                    threads.add(Thread.currentThread().getName());
                    steps.incrementAndGet();
                    return n + 1;
                }, (world, n) -> {
                    if (n != 8 || Thread.currentThread()!=owner || release.getCount()==0) wrongOwner.set(true);
                    world.setBlockAndUpdate(new BlockPos(386, 85, 386), Blocks.GOLD_BLOCK.defaultBlockState());
                }));
        observe("adjacent", RegionScheduler.submitIndependent(server, Level.OVERWORLD, -20, -24,
                world -> 0, n -> {
                    if (release.getCount()!=0) throw new IllegalStateException("Neighbour conflict");
                    return 1;
                }, (world, n) -> world.setBlockAndUpdate(new BlockPos(-318, 85, -382), Blocks.EMERALD_BLOCK.defaultBlockState())));
        token = new ItemEntity(server.overworld(), -380.5, 82, -380.5, new ItemStack(Items.STICK));
        token.setNoGravity(true);
        token.setDeltaMovement(0, 0, 0);
        if (!server.overworld().addFreshEntity(token)) throw new IllegalStateException("Token rejected");
        observe("moved", RegionScheduler.submitIndependentEntity(server, Level.OVERWORLD, token.getUUID(),
                entity -> { System.out.println("RF_CLOCK_CAPTURED"); return entity.getId(); }, n -> n,
                (entity, n) -> { throw new IllegalStateException("Stale result committed"); }));
        var cancelled = RegionScheduler.submitIndependent(server, Level.OVERWORLD, 24, 24,
                world -> 1, n -> n, (world,n) -> { throw new IllegalStateException("Cancelled result committed"); });
        if (!cancelled.cancel()) throw new IllegalStateException("Cannot cancel");
        observe("cancel", cancelled);
        observe("unloaded", RegionScheduler.submitIndependent(server, Level.OVERWORLD, 110000, 110000,
                world -> { throw new IllegalStateException("Force-loaded chunk"); }, n -> n, (world,n) -> {}));
        observe("error", RegionScheduler.submitIndependent(server, Level.OVERWORLD, 24, 24,
                world -> 1, n -> { throw new IllegalArgumentException("Deliberate fixture failure"); }, (world,n) -> {}));
        return 1;
    }
    private int report(MinecraftServer server) {
        long elapsed = server.overworld().getGameTime() - started;
        int local = 0, remote = 0, apples = 0;
        for (var e : server.overworld().getAllEntities()) {
            if (e instanceof ItemEntity drop && drop.getTags().contains("rf_clock")) {
                if (drop.getX() < 0 && drop.getZ() < 0) local++;
                else remote++;
                apples += drop.getItem().getCount();
            }
        }
        System.out.println("RF_CLOCK_RESULT elapsed=" + elapsed + " steps=" + steps + " local=" + local
                + " remote=" + remote + " apples=" + apples + " held=" + (release!=null && release.getCount()!=0)
                + " wrongOwner=" + wrongOwner + " outcomes=" + outcomes + " threads=" + new TreeSet<>(threads));
        return 1;
    }
}

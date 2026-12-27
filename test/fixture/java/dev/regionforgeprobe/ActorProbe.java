package dev.regionforgeprobe;

import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.entity.living.LivingEvent;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;

/** Observe actual Forge LivingTick callbacks without depending on the implementation. */
final class ActorProbe {
    private volatile Observation current;
    private static final class Observation {
        final Thread owner = Thread.currentThread();
        final Set<String> threads = ConcurrentHashMap.newKeySet();
        final Set<Integer> occupied = ConcurrentHashMap.newKeySet();
        final ConcurrentHashMap<UUID, Integer> last = new ConcurrentHashMap<>();
        final AtomicInteger concurrent = new AtomicInteger(), peak = new AtomicInteger(), events = new AtomicInteger();
        final AtomicInteger collisions = new AtomicInteger(), wrongOwner = new AtomicInteger(), gaps = new AtomicInteger();
        final AtomicInteger moves = new AtomicInteger(), duplicates = new AtomicInteger();
        final long started;
        Observation(long started) { this.started = started; }
    }

    ActorProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::tick);
        MinecraftForge.EVENT_BUS.addListener(this::move);
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rflive").requires(src -> src.hasPermission(4))
                .then(Commands.literal("start").executes(ctx -> {
                    var server = ctx.getSource().getServer();
                    current = new Observation(server.overworld().getGameTime());
                    System.out.println("RF_LIVE_STARTED");
                    return 1;
                }))
                .then(Commands.literal("cross").executes(ctx -> {
                    for (var e : ctx.getSource().getServer().overworld().getAllEntities()) {
                        if (!e.getTags().contains("rf_cross")) continue;
                        int x = ((int) Math.floor(e.getX()) >> 4) << 4;
                        e.setPos(x + 15.98, e.getY(), e.getZ());
                        e.setDeltaMovement(0.6, 0.0, 0.0);
                    }
                    return 1;
                }))
                .then(Commands.literal("report").executes(ctx -> report(ctx.getSource().getServer())))
                .then(Commands.literal("stop").executes(ctx -> {
                    report(ctx.getSource().getServer());
                    current = null;
                    return 1;
                })));
    }

    private void tick(LivingEvent.LivingTickEvent event) {
        var o = current;
        if (o == null) return;
        Entity entity = event.getEntity();
        if (entity.level().dimension() != Level.OVERWORLD || !entity.getTags().contains("rf_live")) return;
        int region = (entity.getX() < 0 ? 0 : 1) + (entity.getZ() < 0 ? 0 : 2);
        boolean entered = o.occupied.add(region);
        if (!entered) o.collisions.incrementAndGet();
        int active = o.concurrent.incrementAndGet();
        try {
            o.peak.accumulateAndGet(active, Math::max);
            o.threads.add(Thread.currentThread().getName());
            int tick = (int) entity.level().getGameTime();
            Integer before = o.last.put(entity.getUUID(), tick);
            if (before != null) {
                if (before == tick) o.duplicates.incrementAndGet();
                if (before + 1 != tick) o.gaps.incrementAndGet();
            }
            // Give independent visitors a short observable overlap window.
            // This probe is never installed for performance measurements.
            if (o.events.incrementAndGet() <= 32) LockSupport.parkNanos(500_000L);
        } finally {
            o.concurrent.decrementAndGet();
            if (entered) o.occupied.remove(region);
        }
    }
    private void move(EntityEvent.EnteringSection event) {
        var o = current;
        if (o == null || !event.getEntity().getTags().contains("rf_live") || !event.didChunkChange()) return;
        if (Thread.currentThread() != o.owner) o.wrongOwner.incrementAndGet();
        o.moves.incrementAndGet();
    }
    private int report(MinecraftServer server) {
        int animals = 0, drops = 0, count = 0, minAge = Integer.MAX_VALUE, moved = 0;
        for (var e : server.overworld().getAllEntities()) {
            if (e.getTags().contains("rf_live") && e instanceof Animal) {
                animals++;
                if (e.getTags().contains("rf_cross") && (e.getBlockX() & 31) >= 16) moved++;
            }
            if (e.getTags().contains("rf_item") && e instanceof ItemEntity item) {
                drops++;
                count += item.getItem().getCount();
                minAge = Math.min(minAge, item.getAge());
            }
        }
        var o = current;
        var proof = o == null ? "" : " elapsed=" + (server.overworld().getGameTime() - o.started)
                + " events=" + o.events + " unique=" + o.last.size() + " overlap=" + o.peak
                + " localCollisions=" + o.collisions + " duplicates=" + o.duplicates + " gaps=" + o.gaps
                + " sectionMoves=" + o.moves + " wrongOwner=" + o.wrongOwner + " threads=" + new TreeSet<>(o.threads);
        System.out.println("RF_LIVE_RESULT animals=" + animals + " drops=" + drops + " itemCount=" + count
                + " minAge=" + minAge + " moved=" + moved + proof);
        return 1;
    }
}

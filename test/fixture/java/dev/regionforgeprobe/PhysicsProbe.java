package dev.regionforgeprobe;

import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.level.BlockEvent;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;

/** The observer knows only the Forge event bus and the game, never the engine's counters. */
final class PhysicsProbe {
    private volatile Watch watch;
    private static final class Watch {
        final Thread owner = Thread.currentThread();
        final AtomicInteger spawned = new AtomicInteger(), wrongOwner = new AtomicInteger();
        final long[] positions = new long[1024];
        long firstTick = -1, lastTick = -1;
        final AtomicInteger calls = new AtomicInteger(), active = new AtomicInteger(), simultaneous = new AtomicInteger();
        final Set<String> threads = ConcurrentHashMap.newKeySet();
        final AtomicInteger later = new AtomicInteger();
    }
    PhysicsProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::source);
        MinecraftForge.EVENT_BUS.addListener(this::join);
    }
    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfphysics").requires(src -> src.hasPermission(4))
                .then(Commands.literal("start").executes(ctx -> { watch = new Watch(); return 1; }))
                .then(Commands.literal("order").executes(ctx -> {
                    var w = watch;
                    if (w == null || Thread.currentThread() != w.owner) return 0;
                    int count = w.spawned.get();
                    System.out.println("RF_PHYSICS_ORDER spawned="+count+" wrongOwner="+w.wrongOwner
                            +" firstTick="+w.firstTick+" lastTick="+w.lastTick
                            +" positions="+Arrays.toString(Arrays.copyOf(w.positions, Math.min(count,w.positions.length))));
                    return 1;
                }))
                .then(Commands.literal("report").executes(ctx -> report(ctx.getSource().getServer()))));
    }
    private void join(EntityJoinLevelEvent event) {
        var w = watch;
        if (w == null || event.getLevel().dimension() != Level.OVERWORLD || !(event.getEntity() instanceof FallingBlockEntity)) return;
        int index = w.spawned.getAndIncrement();
        if (Thread.currentThread() != w.owner) w.wrongOwner.incrementAndGet();
        else if (index < w.positions.length) {
            w.lastTick = event.getEntity().level().getGameTime();
            if (index == 0) w.firstTick = w.lastTick;
            w.positions[index] = event.getEntity().blockPosition().asLong();
        }
    }
    private void source(BlockEvent.CreateFluidSourceEvent event) {
        var w = watch;
        if (w == null || event.getLevel().dimension() != Level.OVERWORLD) return;
        w.threads.add(Thread.currentThread().getName());
        w.simultaneous.accumulateAndGet(w.active.incrementAndGet(),Math::max);
        try {
            int n = w.calls.incrementAndGet();
            if (n <= 32) LockSupport.parkNanos(350_000L);
            var pos = event.getPos();
            if (event.getLevel().getFluidTicks().willTickThisTick(pos, Fluids.WATER)) w.later.incrementAndGet();
        } finally { w.active.decrementAndGet(); }
    }
    private int report(MinecraftServer server) {
        int falling=0, orbs=0, xp=0, material=0, water=0, source=0;
        var level = server.overworld();
        for (var e : level.getAllEntities()) {
            if (e instanceof FallingBlockEntity) falling++;
            if (e instanceof ExperienceOrb orb && e.getTags().contains("rf_orb")) {
                var tag = orb.saveWithoutId(new CompoundTag());
                orbs++;
                xp += orb.getValue() * Math.max(1,tag.getInt("Count"));
            }
        }
        int group=0;
        for (int z : new int[]{-384,384}) for(int x : new int[]{-384,384}) {
            var expected = switch(group++) { case 1 -> Blocks.RED_SAND; case 2 -> Blocks.GRAVEL; default -> Blocks.SAND; };
            for (int i=1;i<=14;i++) for(int j=1;j<=14;j++) {
                var pos = new BlockPos(x+i,71,z+j);
                if (level.getBlockState(pos).is(expected)) material++;
                for(int h=1;h<=3;h++) {
                    var fluid = level.getFluidState(pos.above(h));
                    if (fluid.getType()==Fluids.WATER||fluid.getType()==Fluids.FLOWING_WATER) water++;
                    if (fluid.getType()==Fluids.WATER && fluid.isSource()) source++;
                }
            }
        }
        var w=watch;
        String detail = w==null ? "" : " spawned="+w.spawned+" wrongOwner="+w.wrongOwner+" sourceEvents="+w.calls
                +" sourcePeak="+w.simultaneous+" futureTicks="+w.later+" threads="+new TreeSet<>(w.threads);
        System.out.println("RF_PHYSICS_RESULT material="+material+" water="+water+" sources="+source+" falling="+falling
                +" orbs="+orbs+" xp="+xp+detail);
        return 1;
    }
}

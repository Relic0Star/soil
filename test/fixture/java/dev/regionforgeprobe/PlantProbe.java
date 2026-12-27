package dev.regionforgeprobe;

import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.level.BlockEvent.CropGrowEvent;
import net.minecraftforge.eventbus.api.Event;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/** Forge's actual crop hook can allow, deny and observe a transition. */
final class PlantProbe {
    private volatile boolean enabled;
    private final AtomicInteger pre = new AtomicInteger(), denied = new AtomicInteger(), post = new AtomicInteger();
    private final AtomicInteger bad = new AtomicInteger(), active = new AtomicInteger(), peak = new AtomicInteger();
    private final Set<String> threads = ConcurrentHashMap.newKeySet();
    private final Set<Long> busy = ConcurrentHashMap.newKeySet();

    PlantProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::before);
        MinecraftForge.EVENT_BUS.addListener(this::after);
    }
    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfplant").requires(src -> src.hasPermission(4))
                .then(Commands.literal("load").executes(ctx -> tickets(ctx.getSource().getServer().overworld(), true)))
                .then(Commands.literal("unload").executes(ctx -> tickets(ctx.getSource().getServer().overworld(), false)))
                .then(Commands.literal("report").executes(ctx -> report(ctx.getSource().getServer().overworld()))));
    }
    private int tickets(ServerLevel world, boolean load) {
        enabled = load;
        for (int x : new int[]{-384,384}) for (int z : new int[]{-384,384}) {
            ForgeChunkManager.forceChunk(world, "regionforgeprobe", new BlockPos(x,77,z), x>>4,z>>4,load,true);
        }
        return 1;
    }
    private static boolean reserved(BlockPos pos) { return (pos.getX()&15)==1 && (pos.getZ()&15)==1; }
    private void before(CropGrowEvent.Pre event) {
        if (!enabled || event.getPos().getY()!=79 || !(event.getState().getBlock() instanceof CropBlock)) return;
        var pos = event.getPos();
        long chunk = net.minecraft.world.level.ChunkPos.asLong(pos.getX()>>4,pos.getZ()>>4);
        if (!busy.add(chunk)) bad.incrementAndGet();
        peak.accumulateAndGet(active.incrementAndGet(), Math::max);
        try {
            threads.add(Thread.currentThread().getName());
            if (pre.incrementAndGet()<=40) LockSupport.parkNanos(200_000L);
            if (reserved(pos)) {
                denied.incrementAndGet();
                event.setResult(Event.Result.DENY);
            } else event.setResult(Event.Result.ALLOW);
        } finally {
            active.decrementAndGet();
            busy.remove(chunk);
        }
    }
    private void after(CropGrowEvent.Post event) {
        if (!enabled || event.getPos().getY()!=79 || !(event.getOriginalState().getBlock() instanceof CropBlock crop)) return;
        if (reserved(event.getPos()) || !event.getState().is(crop)
                || crop.getAge(event.getState())!=crop.getAge(event.getOriginalState())+1) bad.incrementAndGet();
        post.incrementAndGet();
    }
    private int report(ServerLevel world) {
        int mature=0, blocked=0, soil=0, dry=0, invalid=0, plants=0;
        for (int x : new int[]{-384,384}) for (int z : new int[]{-384,384}) {
            if (world.getBlockState(new BlockPos(x+2,70,z+2)).is(Blocks.DIRT)) dry++;
            for (int i=1; i<=14; i++) for (int j=1; j<=14; j++) {
                if ((i==4||i==11) && (j==4||j==11)) continue;
                var pos = new BlockPos(x+i,79,z+j);
                var state = world.getBlockState(pos);
                var ground = world.getBlockState(pos.below());
                if (ground.is(Blocks.FARMLAND) && ground.getValue(FarmBlock.MOISTURE)==7) soil++;
                if (!(state.getBlock() instanceof CropBlock crop)) { invalid++; continue; }
                plants++;
                if (crop.isMaxAge(state)) mature++;
                if (reserved(pos)) {
                    if (crop.getAge(state)==0) blocked++;
                    else invalid++;
                }
            }
        }
        System.out.println("RF_PLANT_RESULT plants="+plants+" mature="+mature+" blocked="+blocked+" soil="+soil+" dry="+dry
                +" bad="+(invalid+bad.get())+" pre="+pre+" denied="+denied+" post="+post+" overlap="+peak
                +" threads="+new TreeSet<>(threads));
        return 1;
    }
}

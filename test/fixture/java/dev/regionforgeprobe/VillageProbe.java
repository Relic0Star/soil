package dev.regionforgeprobe;

import net.minecraft.commands.Commands;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@SuppressWarnings("deprecation")
final class VillageProbe {
    private volatile Thread owner;
    private volatile RetryProbe retry;
    private static final BlockPos PROBE = new BlockPos(1608,79,1608);
    private volatile boolean verifying;
    private final AtomicInteger graphRounds = new AtomicInteger(), graphWorkers = new AtomicInteger(), graphErrors = new AtomicInteger();
    private final AtomicInteger idle = new AtomicInteger(), bound = new AtomicInteger(), wrong = new AtomicInteger();
    private final Set<String> workers = ConcurrentHashMap.newKeySet();

    VillageProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::tick);
    }
    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfvillage").requires(src -> src.hasPermission(4))
                .then(Commands.literal("start").executes(ctx -> { retry = new RetryProbe(); owner = Thread.currentThread(); return 1; }))
                .then(Commands.literal("graph").executes(ctx -> { verifying = true; return 1; }))
                .then(Commands.literal("report").executes(ctx -> report(ctx.getSource().getServer()))));
    }
    private void tick(LivingEvent.LivingTickEvent event) {
        if (owner == null || !(event.getEntity() instanceof Villager v) || !v.getTags().contains("rf_job")) return;
        retry.sample(v);
        // One designated villager only. Change a remote ticket via the
        // original owner callbacks, read the dirty graph immediately, then
        // read a second, already settled section while still in this event.
        if (verifying && v.getTags().contains("rf_query") && graphRounds.get() < 24) {
            var manager = ((ServerLevel) v.level()).getPoiManager();
            var section = SectionPos.of(PROBE);
            var next = SectionPos.of(section.x()+2,section.y(),section.z());
            int before = manager.sectionsToVillage(section);
            // Unseen sections map to 7. When the last occupied site is
            // released the vanilla level graph settles at its cap of 6.
            if (before!=(graphRounds.get()==0 ? 7 : 6)) graphErrors.incrementAndGet();
            var reserved = manager.take(type -> type.is(PoiTypes.FARMER),
                    (type, p) -> PROBE.equals(p), PROBE, 1);
            int taken = manager.sectionsToVillage(section), nearby = manager.sectionsToVillage(next);
            int claimed = manager.getFreeTickets(PROBE);
            boolean released = manager.release(PROBE);
            int after = manager.sectionsToVillage(section), remote = manager.sectionsToVillage(next);
            int freed = manager.getFreeTickets(PROBE);
            if (graphRounds.get()<3) System.out.println("RF_GRAPH_DETAIL before="+before+" take="+reserved.isPresent()
                    +" occupied="+taken+" near="+nearby+" available="+claimed+" release="+released
                    +" after="+after+" remote="+remote+" freed="+freed);
            if (reserved.isEmpty() || taken!=0 || nearby!=2 || claimed!=0) graphErrors.incrementAndGet();
            if (!released || after!=6 || remote!=6 || freed!=1) graphErrors.incrementAndGet();
            if (Thread.currentThread()!=owner) graphWorkers.incrementAndGet();
            graphRounds.incrementAndGet();
        }
        boolean employed = v.getVillagerData().getProfession() == VillagerProfession.FARMER;
        if (employed) {
            bound.incrementAndGet();
            if (Thread.currentThread()!=owner) wrong.incrementAndGet();
        } else if (Thread.currentThread()!=owner) {
            idle.incrementAndGet();
            workers.add(Thread.currentThread().getName());
        }
    }
    private int report(MinecraftServer server) {
        var level = server.overworld();
        int farmers=0, people=0, active=0, invalid=0;
        var unique = new HashSet<GlobalPos>();
        for (var e : level.getAllEntities()) if (e instanceof Villager v && v.getTags().contains("rf_job")) {
            people++;
            if (v.getVillagerData().getProfession() == VillagerProfession.FARMER) farmers++;
            var job = v.getBrain().getMemory(MemoryModuleType.JOB_SITE).orElse(null);
            if (job != null) {
                active++;
                unique.add(job);
                if (job.dimension()!=Level.OVERWORLD || !level.getBlockState(job.pos()).is(Blocks.COMPOSTER)
                        || level.getPoiManager().getFreeTickets(job.pos())!=0) invalid++;
            }
        }
        System.out.println("RF_VILLAGE_RESULT people="+people+" farmers="+farmers+" jobs="+active+" sites="+unique.size()
                +" invalid="+invalid+" idleWorkers="+idle+" farmerTicks="+bound+" wrongOwner="+wrong
                +retry.report()+" graphRounds="+graphRounds+" graphWorkers="+graphWorkers+" graphErrors="+graphErrors+" threads="+new TreeSet<>(workers));
        return 1;
    }
}

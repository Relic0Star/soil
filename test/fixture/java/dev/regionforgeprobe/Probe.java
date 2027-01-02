package dev.regionforgeprobe;

import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import dev.regionforge.api.RegionTask.Outcome;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Disposable test mod. The reentry regression also exercises the owner tick directly. */
@Mod("regionforgeprobe")
public final class Probe {
    public Probe() {
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        new ActorProbe();
        new SpawnTableProbe();
        new StepProbe();
        new ClimbProbe();
        new ClockProbe();
        new ResidentProbe();
        new SessionProbe();
        new RespawnProbe();
        new ForgeActorProbe();
        new PlayerReentryProbe();
        new EntityJobProbe();
        new BlockJobProbe();
        new PhysicsProbe();
        new FallingProbe();
        new VillageProbe();
        new PlantProbe();
        new CircuitProbe();
        new HopperProbe();
        new InventoryProbe();
        new InventoryPlanProbe();
        new InventoryGuardProbe();
        new EnergyPlanProbe();
        new RealEnergyProbe();
        new FurnaceAdmissionProbe();
        new FurnacePulseProbe();
        new CampfirePulseProbe();
        new QueueReplacementProbe();
        new MachinePowerProbe();
        new StorageNetworkProbe();
        new PartialInventoryProbe();
        new ModInventoryProbe();
        new RecipeProbe();
    }
    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfprobe").requires(src -> src.hasPermission(4))
                .then(Commands.literal("flush").requires(s -> s.getEntity()==null && s.withSource(s.getServer())==s)
                        .executes(ctx -> FlushProbe.run(ctx.getSource().getServer())))
                .executes(ctx -> { submit(ctx.getSource().getServer()); return 1; }));
    }

    private static void require(boolean test) {
        if (!test) throw new IllegalStateException("Probe assertion failed");
    }
    private record Answer(int n, String thread) {}
    private static void submit(MinecraftServer server) {
        var level = server.overworld();
        var owner = Thread.currentThread();
        var order = new ArrayList<Integer>();
        var names = new TreeSet<String>();
        var checks = new ArrayList<CompletableFuture<?>>();
        for (int k = 0; k < 4; k++) {
            final int i = k, x = (i % 2 == 0 ? -256 : 256), z = (i < 2 ? -256 : 256);
            var ticket = RegionScheduler.submit(server, Level.OVERWORLD, x >> 4, z >> 4, world -> {
                require(Thread.currentThread() == owner && world == level);
                return world.getBlockState(new BlockPos(x, 70, z)).is(Blocks.GLASS) ? i : -1;
            }, value -> new Answer(value * 17, Thread.currentThread().getName()), (world, answer) -> {
                require(Thread.currentThread() == owner && answer.n() == i * 17);
                names.add(answer.thread());
                order.add(i);
                world.setBlockAndUpdate(new BlockPos(x + 14, 113, z + 14), Blocks.GOLD_BLOCK.defaultBlockState());
            });
            expect(checks, ticket, Outcome.COMMITTED);
        }
        var missing = RegionScheduler.submit(server, Level.OVERWORLD, 100000, 100000,
                world -> { throw new IllegalStateException("Force load"); }, x -> x, (world, x) -> require(false));
        expect(checks, missing, Outcome.UNLOADED);
        var cancelled = RegionScheduler.submit(server, Level.OVERWORLD, -16, -16,
                world -> { throw new IllegalStateException("Cancelled task captured"); }, x -> x, (world, x) -> require(false));
        require(cancelled.cancel());
        expect(checks, cancelled, Outcome.CANCELLED);
        var failure = RegionScheduler.submit(server, Level.OVERWORLD, 16, -16,
                world -> 3, x -> { throw new IllegalArgumentException("Intentional fixture failure"); },
                (world, x) -> require(false));
        checks.add(failure.result().handle((o, error) -> {
            require(error != null && Thread.currentThread() == owner);
            return true;
        }).toCompletableFuture());
        var item = new ItemEntity(level, -252.5, 90, -252.5, new ItemStack(Items.STICK));
        item.setNoGravity(true);
        require(level.addFreshEntity(item));
        var move = RegionScheduler.submitEntity(server, Level.OVERWORLD, item.getUUID(), entity -> {
            require(entity == item && Thread.currentThread() == owner);
            return entity.getX();
        }, x -> x + 513.0, (entity, x) -> {
            require(entity == item && Thread.currentThread() == owner);
            entity.setPos(x, 90, 260.5);
        });
        expect(checks, move, Outcome.COMMITTED);
        var stale = RegionScheduler.submitEntity(server, Level.OVERWORLD, item.getUUID(),
                entity -> entity.getId(), id -> id, (entity, id) -> require(false));
        expect(checks, stale, Outcome.STALE);
        CompletableFuture.allOf(checks.toArray(CompletableFuture[]::new)).whenComplete((empty, ex) -> {
            item.discard();
            if (ex != null || !order.equals(List.of(0, 1, 2, 3)) || Thread.currentThread() != owner
                    || level.getChunkSource().getChunkNow(100000, 100000) != null) {
                System.err.println("RF_API_FAILED " + order + " " + ex);
                if (ex != null) ex.printStackTrace();
            } else System.out.println("RF_API_PASS commits=5 unloaded=1 cancelled=1 stale=1 isolatedError=1 threads=" + names);
        });
    }
    private static void expect(List<CompletableFuture<?>> checks, RegionTask task, Outcome expected) {
        checks.add(task.result().thenAccept(outcome -> {
            if (outcome != expected) throw new IllegalStateException("Expected " + expected + ", got " + outcome);
        }).toCompletableFuture());
    }
}

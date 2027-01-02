package dev.regionforgeprobe;

import dev.regionforge.api.EnergySnapshot;
import dev.regionforge.api.RegionScheduler;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.event.RegisterCommandsEvent;

/** Two plans compete to charge each idle machine through its real top face. */
final class RealEnergyProbe {
    private static final List<String> BLOCKS = List.of("mekanism:crusher", "refinedstorage:controller");

    RealEnergyProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    private static boolean fixture(MinecraftServer server) {
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return server.isDedicatedServer() && name != null && name.toString().matches("rf-realenergy-[a-z0-9-]{1,30}")
                && Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfrealenergy")
                .requires(s -> s.hasPermission(4) && fixture(s.getServer()))
                .then(Commands.literal("start").executes(c -> visit(c.getSource().getServer(), true)))
                .then(Commands.literal("verify").executes(c -> visit(c.getSource().getServer(), false))));
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private static IEnergyStorage energy(BlockEntity target) {
        return target.getCapability(ForgeCapabilities.ENERGY, Direction.UP).resolve().orElseThrow();
    }

    private record Charge(EnergySnapshot initial, int amount) {}

    // The worker sees only the detached snapshot and a finite FE allowance.
    private static Charge plan(EnergySnapshot snapshot, int allowance) {
        require(Thread.currentThread().getName().startsWith("RegionForge-Clock-"), "Inline energy plan");
        require(snapshot.canReceive() && snapshot.stored() == 0 && snapshot.capacity() > 0, "Unexpected input");
        return new Charge(snapshot, Math.min(allowance, snapshot.capacity() - snapshot.stored()));
    }

    private static void submit(BlockEntity block, Thread owner, int allowance, String key) {
        var job = RegionScheduler.planEnergy(block, Direction.UP, snapshot -> plan(snapshot, allowance), (current, charge) -> {
            require(Thread.currentThread() == owner && current == block && !current.isRemoved(), "Bad target " + key);
            var view = energy(current);
            var initial = charge.initial();
            int before = view.getEnergyStored();
            require(before == initial.stored() && view.getMaxEnergyStored() == initial.capacity()
                    && view.canReceive() == initial.canReceive() && view.canExtract() == initial.canExtract(),
                    "Changed energy view " + key);
            int simulated = view.receiveEnergy(charge.amount(), true);
            require(simulated > 0 && simulated <= charge.amount() && view.getEnergyStored() == before,
                    "Bad simulation " + key);
            int accepted = view.receiveEnergy(charge.amount(), false);
            int after = view.getEnergyStored();
            require(accepted == simulated && after == before + accepted, "Bad FE balance " + key);
            System.out.println("RF_REAL_ENERGY_COMMIT " + key + " planned=" + charge.amount()
                    + " accepted=" + accepted + " before=" + before + " after=" + after);
        });
        job.result().whenComplete((outcome, error) -> System.out.println("RF_REAL_ENERGY_RESULT " + key
                + " outcome=" + outcome + " owner=" + (Thread.currentThread() == owner) + " error=" + error));
    }

    private static int visit(MinecraftServer server, boolean start) {
        var owner = server.getRunningThread();
        require(fixture(server) && Thread.currentThread() == owner, "Wrong world or thread");
        var chunks = server.overworld().getChunkSource();
        for (int lane = 0; lane < 4; lane++) for (int kind = 0; kind < BLOCKS.size(); kind++) {
            var pos = new BlockPos((lane < 2 ? -384 : 384) + 4 + 6 * kind, 80, (lane % 2 == 0 ? -384 : 384) + 8);
            var chunk = chunks.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            var block = chunk == null ? null : chunk.getBlockEntities().get(pos);
            var id = BLOCKS.get(kind);
            String key = "block=" + id + " lane=" + lane;
            require(block != null && !block.isRemoved()
                    && BuiltInRegistries.BLOCK.getKey(block.getBlockState().getBlock()).toString().equals(id), "Missing " + key);
            var view = energy(block);
            int allowance = 1200 + 200 * lane + 100 * kind;
            int stored = view.getEnergyStored();
            require(stored == (start ? 0 : allowance) && view.getMaxEnergyStored() >= allowance,
                    "Unexpected balance " + key + " stored=" + stored);
            if (start) {
                // Both captures finish inside this command before either result can be applied.
                for (int i = 0; i < 2; i++) submit(block, owner, allowance, key + " attempt=" + i);
            } else {
                System.out.println("RF_REAL_ENERGY_CHECK " + key + " stored=" + stored + " capacity=" + view.getMaxEnergyStored());
            }
        }
        return 1;
    }
}

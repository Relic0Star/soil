package dev.regionforgeprobe;

import dev.regionforge.api.EnergySnapshot;
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.EnchantmentTableBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.capabilities.ICapabilityProvider;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.event.RegisterCommandsEvent;

/** A controlled, transient energy provider attached only to tables placed by this command. */
final class EnergyPlanProbe {
    private enum Case { OFF, RESET_CAPTURE, MISSING, INVALIDATE_CAPTURE, SWAP_CAPTURE, NEW_WRAPPER, REENTER,
        STORED, CAPACITY, RECEIVE, EXTRACT, INVALIDATE,
        PROVIDER, SWAP_DURING_READ, REPLACE, CANCEL, CANCEL_READ, READ, VALIDATE, COMMIT, THREAD, AFTER }
    private static final Direction FACE = Direction.WEST;
    private static final ResourceLocation KEY = ResourceLocation.fromNamespaceAndPath("regionforgeprobe", "energy");
    private static final int INITIAL = 4_000_007, MAX = 4_000_518;
    private final ThreadLocal<Endpoint> installing = new ThreadLocal<>();

    EnergyPlanProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::register);
        MinecraftForge.EVENT_BUS.addGenericListener(BlockEntity.class, this::attach);
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected energy plan state");
    }

    private static boolean fixture(MinecraftServer server) {
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return server.isDedicatedServer() && name != null && name.toString().startsWith("rf-energyplan-")
                && Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfenergyplan")
                .requires(s -> s.hasPermission(4) && fixture(s.getServer()))
                .then(Commands.literal("stopped").executes(c -> submit(c.getSource().getServer().overworld(), Case.OFF)))
                .then(Commands.literal("start").executes(c -> {
                    for (var sample : Case.values()) if (sample != Case.OFF && sample != Case.AFTER)
                        submit(c.getSource().getServer().overworld(), sample);
                    return 1;
                }))
                .then(Commands.literal("after").executes(c -> submit(c.getSource().getServer().overworld(), Case.AFTER))));
    }

    private void attach(AttachCapabilitiesEvent<BlockEntity> event) {
        var endpoint = installing.get();
        if (endpoint == null || !(event.getObject() instanceof EnchantmentTableBlockEntity table)
                || !table.getBlockPos().equals(endpoint.pos)) return;
        endpoint.target = table;
        event.addCapability(KEY, endpoint);
        event.addListener(() -> endpoint.view.invalidate());
    }

    private static final class Endpoint implements ICapabilityProvider {
        final Thread owner = Thread.currentThread();
        final IllegalStateException marker = new IllegalStateException("controlled energy callback");
        final Case sample;
        final BlockPos pos;
        EnchantmentTableBlockEntity target;
        RegionTask task;
        LazyOptional<IEnergyStorage> view;
        int queries, reads, commits, stored = INITIAL, capacity = MAX;
        boolean receive = true, extract, closed;

        Endpoint(Case sample) {
            this.sample = sample;
            pos = new BlockPos(385 + sample.ordinal() % 8, 79, 386 + sample.ordinal() / 8);
            replace();
        }

        void replace() {
            view = LazyOptional.of(() -> {
                check();
                return new Storage();
            });
        }

        void check() {
            if (closed) System.out.println("RF_ENERGY_LATE sample=" + sample);
            require(Thread.currentThread() == owner && !closed);
        }

        @Override public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction face) {
            if (cap != ForgeCapabilities.ENERGY) return LazyOptional.empty();
            queries++;
            check();
            require(face == FACE);
            return sample == Case.MISSING ? LazyOptional.empty() : view.cast();
        }

        private final class Storage implements IEnergyStorage {
            private void read() {
                check();
                reads++;
                // Once the first changed value is visible, no later getter is safe.
                if ((sample == Case.STORED && reads > 5) || (sample == Case.CAPACITY && reads > 6)
                        || (sample == Case.RECEIVE && reads > 7)) throw marker;
                if (sample == Case.READ || (sample == Case.VALIDATE && task != null)) throw marker;
                if (sample == Case.RESET_CAPTURE) {
                    var server = target.getLevel().getServer();
                    var source = server.createCommandSourceStack().withSuppressedOutput();
                    require(server.getCommands().performPrefixedCommand(source,"regionforge off") == 1);
                    require(server.getCommands().performPrefixedCommand(source,"regionforge auto") == 1);
                    closed = true;
                }
                if (sample == Case.SWAP_CAPTURE && reads == 1) replace();
                if (sample == Case.REENTER && reads == 1) {
                    var nested = RegionScheduler.planInventory(target, FACE, s -> 0, (b,r) -> require(false));
                    require(nested.result().toCompletableFuture().getNow(null) == RegionTask.Outcome.OVERLOADED);
                }
                if (sample == Case.INVALIDATE_CAPTURE) {
                    view.invalidate();
                    closed = true;
                }
                if (sample == Case.CANCEL_READ && task != null) {
                    require(task.cancel());
                    closed = true;
                }
                // Leave the old optional valid and exchange identical providers on the last validation read.
                if (sample == Case.SWAP_DURING_READ && reads == 8) replace();
            }

            @Override public int getEnergyStored() { read(); return stored; }
            @Override public int getMaxEnergyStored() { read(); return capacity; }
            @Override public boolean canReceive() { read(); return receive; }
            @Override public boolean canExtract() { read(); return extract; }
            @Override public int receiveEnergy(int amount, boolean simulate) { return forbidden(simulate); }
            @Override public int extractEnergy(int amount, boolean simulate) { return forbidden(simulate); }
            private int forbidden(boolean simulate) {
                System.out.println("RF_ENERGY_TRANSFER sample=" + sample + " simulate=" + simulate);
                throw new AssertionError("Energy planning invoked a transfer");
            }
        }
    }

    // The worker has no reference to the table, its provider or the task.
    private static int plan(EnergySnapshot snapshot) {
        require(Thread.currentThread().getName().startsWith("RegionForge-Clock-"));
        require(snapshot.stored() == INITIAL && snapshot.capacity() == MAX
                && snapshot.canReceive() && !snapshot.canExtract());
        return snapshot.capacity() - snapshot.stored();
    }

    private Endpoint place(ServerLevel level, Case sample) {
        var e = new Endpoint(sample);
        var chunk = level.getChunkSource().getChunkNow(e.pos.getX() >> 4, e.pos.getZ() >> 4);
        require(chunk != null && level.isEmptyBlock(e.pos));
        installing.set(e);
        try { require(level.setBlock(e.pos, Blocks.ENCHANTING_TABLE.defaultBlockState(), 3)); }
        finally { installing.remove(); }
        require(e.target != null && e.target.getLevel() == level && chunk.getBlockEntities().get(e.pos) == e.target);
        return e;
    }

    private int submit(ServerLevel level, Case sample) {
        require(fixture(level.getServer()) && Thread.currentThread() == level.getServer().getRunningThread());
        var e = place(level, sample);
        if (sample == Case.THREAD) {
            CompletableFuture.runAsync(() -> {
                try { RegionScheduler.planEnergy(e.target, FACE, EnergyPlanProbe::plan, (b,r) -> require(false)); }
                catch (IllegalStateException expected) {
                    System.out.println("RF_ENERGY_THREAD rejected=true queries=" + e.queries);
                    return;
                }
                System.out.println("RF_ENERGY_THREAD rejected=false");
            });
            return 1;
        }
        e.task = RegionScheduler.planEnergy(e.target, FACE, EnergyPlanProbe::plan, (current, amount) -> {
            e.check();
            e.commits++;
            require(e.commits == 1 && current == e.target
                    && current.getLevel() == level && level.getBlockEntity(e.pos) == current && !e.task.cancel());
            require(amount == 511 && e.stored == INITIAL);
            if (sample == Case.COMMIT) throw e.marker;
            require(sample == Case.AFTER || sample == Case.NEW_WRAPPER || sample == Case.REENTER);
            e.stored += amount;
            require(e.stored == e.capacity);
        });
        e.task.result().whenComplete((value, error) -> {
            e.closed = true;
            if (error instanceof CompletionException) error = error.getCause();
            String result = error == null ? value.name() : error == e.marker ? "EXPECTED_ERROR" : "UNEXPECTED";
            System.out.println("RF_ENERGY_RESULT sample=" + sample + " outcome=" + result + " queries=" + e.queries
                    + " reads=" + e.reads + " commits=" + e.commits + " owner=" + (Thread.currentThread() == e.owner)
                    + " closed=" + !e.task.cancel());
        });

        // The owner cannot deliver a completed plan until this command returns.
        switch (sample) {
            case STORED -> e.stored++;
            case CAPACITY -> e.capacity++;
            case RECEIVE -> e.receive = false;
            case EXTRACT -> e.extract = true;
            case INVALIDATE -> { e.view.invalidate(); e.closed = true; }
            case NEW_WRAPPER -> {
                var old = e.view;
                var same = old.resolve().orElseThrow();
                e.view = LazyOptional.of(() -> { e.check(); return same; });
                e.view.addListener(ignored -> old.invalidate());
            }
            case PROVIDER -> e.replace();
            case REPLACE -> {
                require(level.setBlock(e.pos, Blocks.AIR.defaultBlockState(), 3));
                require(place(level, sample).target != e.target);
                e.closed = true;
            }
            case CANCEL -> { require(e.task.cancel()); e.closed = true; }
            default -> { }
        }
        return 1;
    }
}

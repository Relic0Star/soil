package dev.regionforgeprobe;

import com.mojang.serialization.JsonOps;
import dev.regionforge.RegionForge;
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import dev.regionforge.core.CookWindow;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.core.RegionMailbox;
import java.nio.file.*;
import java.util.concurrent.*;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;

/** Stall one real, detached furnace frame immediately after its last interior publication. */
public final class FurnacePulseProbe {
    private static final BlockPos A = new BlockPos(-382, 80, -382), B = new BlockPos(386, 80, 386);
    private static volatile Gate active;
    private FurnaceBlockEntity a, b;
    private IndependentRegions.Stats initial;
    private int warming = -1, stable, samples;
    private boolean rebound;

    // Only detached metadata crosses the thread boundary. The server drains the evidence.
    private static final class Gate {
        final Object dimension;
        final long origin = System.nanoTime(), owner = Thread.currentThread().getId();
        final CountDownLatch release = new CountDownLatch(1);
        final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();
        volatile boolean held, finalFrame;
        Gate(Object dimension) { this.dimension = dimension; }
        long now() { return System.nanoTime() - origin; }
    }

    FurnacePulseProbe() {
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener(this::commands);
        bus.addListener(this::sample);
        bus.addListener(EventPriority.HIGHEST, this::stopping);
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfpulse").requires(s -> s.hasPermission(4))
                .then(Commands.literal("warm").executes(ctx -> warm(ctx.getSource().getServer())))
                .then(Commands.literal("arm").executes(ctx -> arm(ctx.getSource().getServer())))
                .then(Commands.literal("checkpoint").executes(ctx -> checkpoint(ctx.getSource().getServer())))
                .then(Commands.literal("resave").executes(ctx -> resave(ctx.getSource().getServer())))
                .then(Commands.literal("rebind").executes(ctx -> rebind(ctx.getSource().getServer())))
                .then(Commands.literal("release").executes(ctx -> release())));
    }

    private boolean fixture(MinecraftServer server, String scenario) {
        var root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return server.isDedicatedServer() && Thread.currentThread() == server.getRunningThread()
                && root != null && root.toString().matches("rf-" + scenario + "-[a-z0-9-]{1,30}")
                && Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS)
                && RegionForge.engine() != null && RegionForge.engine().furnaces.enabled();
    }

    private boolean ready(MinecraftServer server) {
        var world = server.overworld();
        return fixture(server, "furnacepulse")
                && world.isLoaded(A) && world.isLoaded(B) && world.isEmptyBlock(A) && world.isEmptyBlock(B);
    }

    private int warm(MinecraftServer server) {
        if (warming != -1 || !ready(server)) return 0;
        // Cold worker creation can exceed the adaptive intake budget on the first tick.
        warming = 4;
        for (int cell : new int[]{-24, 24, -24, 24}) {
            RegionScheduler.submitIndependent(server, Level.OVERWORLD, cell, cell,
                    world -> 1, n -> n + 1, (world, n) -> {}).result().whenComplete((result, error) -> {
                if (error != null || result != RegionTask.Outcome.COMMITTED) System.err.println("RF_PULSE_FAILED warm");
                else if (--warming == 0) System.out.println("RF_PULSE_WARM");
            });
        }
        return 1;
    }

    private int arm(MinecraftServer server) {
        if (warming != 0 || a != null || !ready(server)) return 0;
        initial = RegionForge.engine().clocks.stats();
        if (initial.pending() != 0 || initial.ready() != 0 || initial.running() != 0) {
            System.err.println("RF_PULSE_FAILED warmup still active");
            return 0;
        }
        var world = server.overworld();
        a = seed(world, A, 197);
        b = seed(world, B, 188);
        active = new Gate(world.dimension());
        System.out.println("RF_PULSE_ARMED owner=" + active.owner);
        return 1;
    }

    private static FurnaceBlockEntity seed(ServerLevel world, BlockPos pos, int progress) {
        world.setBlock(pos, Blocks.FURNACE.defaultBlockState().setValue(BlockStateProperties.LIT, true), 3);
        var oven = (FurnaceBlockEntity) world.getBlockEntity(pos);
        oven.setItem(0, new ItemStack(Items.IRON_ORE));
        var tag = oven.saveWithoutMetadata();
        tag.putShort("BurnTime", (short) (1601 - progress));
        tag.putShort("CookTime", (short) progress);
        tag.putShort("CookTimeTotal", (short) 200);
        oven.load(tag);
        return oven;
    }

    private int rebind(MinecraftServer server) {
        var gate = active;
        var world = server.overworld();
        if (gate == null || Thread.currentThread().getId() != gate.owner || rebound
                || !gate.held || gate.release.getCount() == 0 || !world.isLoaded(A) || !world.isLoaded(B)
                || world.getBlockEntity(A) != a || world.getBlockEntity(B) != b || a.isRemoved()
                || a.saveWithoutMetadata().getShort("CookTime") != 199 || !b.getItem(2).is(Items.IRON_INGOT)) {
            System.out.println("RF_PULSE_FAILED invalid rebind");
            return 0;
        }
        rebound = true;
        var input = a.getItem(0);
        // Keep the same object and stacks, with no intervening tick or NBT reload.
        world.removeBlockEntity(A);
        boolean removed = a.isRemoved();
        a.reviveCaps();
        world.setBlockEntity(a);
        if (!removed || a.isRemoved() || world.getBlockEntity(A) != a || a.getItem(0) != input) {
            System.out.println("RF_PULSE_FAILED furnace identity or removal state changed unexpectedly");
            return 0;
        }
        System.out.println("RF_PULSE_REBIND tick=" + world.getGameTime() + " ns=" + gate.now() + " owner=" + gate.owner);
        return 1;
    }

    private int checkpoint(MinecraftServer server) {
        var gate = active;
        var world = server.overworld();
        if (gate == null || Thread.currentThread().getId() != gate.owner || !world.noSave()
                || !gate.held || gate.release.getCount() == 0) {
            System.out.println("RF_PULSE_CHECKPOINT RF_PULSE_FAILED invalid checkpoint");
            return 0;
        }
        long tick = world.getGameTime(), begin = gate.now();
        var left = a.saveWithoutMetadata();
        var right = b.saveWithoutMetadata();
        // Use the server's ordered I/O mailbox after the native flush, with only detached NBT in callbacks.
        ChunkStorage storage = world.getChunkSource().chunkMap;
        storage.read(new ChunkPos(A)).thenCombine(storage.read(new ChunkPos(B)), (first, second) ->
                "[" + saved(first.orElseThrow(), A, left) + "," + saved(second.orElseThrow(), B, right) + "]")
                .whenComplete((ovens, error) -> gate.events.add("RF_PULSE_CHECKPOINT tick=" + tick
                        + " beginNs=" + begin + " ns=" + gate.now() + " owner=" + gate.owner
                        + (error == null && gate.held && gate.release.getCount() != 0
                        ? " ovens=" + ovens : " RF_PULSE_FAILED checkpoint " + error)));
        return 1;
    }

    private static int missedRead(String reason) {
        System.out.println("RF_RESAVE_CHECK RF_RESAVE_FAILED " + reason + " RF_READ_DONE");
        return 0;
    }

    private int resave(MinecraftServer server) {
        var world = server.overworld();
        if (!fixture(server, "furnace-resave") || active != null || !world.noSave())
            return missedRead("invalid checkpoint conditions");
        var pos = new ChunkPos(B);
        var chunk = world.getChunkSource().getChunkNow(pos.x, pos.z);
        if (chunk == null) return missedRead("unloaded chunk");
        if (chunk.isUnsaved()) return missedRead("dirty after flush");
        if (!(chunk.getBlockEntities().get(B) instanceof FurnaceBlockEntity oven)) return missedRead("missing furnace");
        long tick = world.getGameTime();
        var expected = oven.saveWithoutMetadata();
        // Complete the ordered read before the harness can ask for another save.
        ChunkStorage storage = world.getChunkSource().chunkMap;
        storage.read(pos).thenApply(nbt -> saved(nbt.orElseThrow(), B, expected))
                .whenComplete((data, error) -> System.out.println("RF_RESAVE_CHECK tick=" + tick
                        + (error == null ? " oven=" + data : " RF_RESAVE_FAILED " + error) + " RF_READ_DONE"));
        return 1;
    }

    private static String saved(CompoundTag chunk, BlockPos pos, CompoundTag expected) {
        var blocks = chunk.getList("block_entities", Tag.TAG_COMPOUND);
        if (chunk.getInt("xPos") != (pos.getX() >> 4) || chunk.getInt("zPos") != (pos.getZ() >> 4)
                || blocks.size() != 1) throw new IllegalStateException("Unexpected furnace chunk at " + pos);
        var oven = blocks.getCompound(0);
        for (String key : new String[]{"CookTime", "CookTimeTotal", "BurnTime", "Items", "RecipesUsed"})
            if (!expected.contains(key) || !expected.get(key).equals(oven.get(key)))
                throw new IllegalStateException("Saved " + key + " differs from owner at " + pos
                        + (key.equals("CookTime") ? " live=" + expected.getShort(key) + " stored=" + oven.getShort(key)
                        + " last=" + chunk.getLong("LastUpdate") : ""));
        var result = NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, oven).getAsJsonObject();
        result.addProperty("last", chunk.getLong("LastUpdate"));
        return result.toString();
    }

    public static long begin() {
        var gate = active;
        return gate == null ? -1 : gate.now();
    }

    public static void burned(AbstractFurnaceBlockEntity oven) {
        var gate = active;
        if (gate == null) return;
        var thread = Thread.currentThread();
        if (thread.getName().startsWith("RegionForge-Clock-") || !(oven.getLevel() instanceof ServerLevel level)
                || !RegionForge.engine().ownsTicks(level.getBlockTicks())) {
            gate.events.add("RF_PULSE_FAILED wrong smelt owner");
            return;
        }
        if (level.dimension() != gate.dimension) return;
        var pos = oven.getBlockPos();
        if (pos.equals(A) || pos.equals(B))
            gate.events.add("RF_PULSE_BURN side=" + (pos.equals(A) ? "A" : "B") + " ns=" + gate.now()
                    + " tick=" + level.getGameTime() + " writer=" + thread.getId() + " owns=1");
    }

    /** The owner can see the publication before the worker returns from compute. */
    public static void published(RegionMailbox.Location<?> cell, CookWindow[] windows, int step, long begin) {
        var gate = active;
        if (gate == null || cell.dimension() != gate.dimension) return;
        int x = cell.chunkX(), z = cell.chunkZ();
        if (x != z || (x != -24 && x != 24)) return;
        var thread = Thread.currentThread();
        if (thread.getId() == gate.owner || !thread.getName().startsWith("RegionForge-Clock-")
                || windows.length != 1) {
            gate.events.add("RF_PULSE_FAILED unexpected worker or frame");
            return;
        }
        long stamp = gate.now(), state = windows[0].sample(windows[0].limit());
        int progress = CookWindow.progress(state), burn = CookWindow.lit(state);
        String worker = " worker=" + thread.getId() + " thread=" + thread.getName();
        gate.events.add("RF_PULSE_FRAME side=" + (x < 0 ? "A" : "B") + " x=" + x + " z=" + z
                + " step=" + step + " beginNs=" + begin + " ns=" + stamp + worker + " windows=" + windows.length
                + " progress=" + progress + " burn=" + burn + " abandoned=" + (windows[0].abandoned() ? 1 : 0));
        if (x == -24 && step == 2) gate.finalFrame = true;
        if (x != -24 || step != 1 || progress != 199 || burn != 1402 || gate.release.getCount() == 0) return;
        gate.events.add("RF_PULSE_HELD ns=" + gate.now() + worker);
        gate.held = true;
        boolean resumed = false;
        try {
            resumed = gate.release.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            gate.held = false;
            gate.events.add("RF_PULSE_RESUMED ns=" + gate.now() + worker + " timeout=" + (resumed ? 0 : 1));
            if (!resumed) gate.events.add("RF_PULSE_FAILED release timed out or interrupted");
        }
    }

    private int release() {
        var gate = active;
        if (gate == null || gate.release.getCount() == 0) return 0;
        long stamp = gate.now();
        gate.release.countDown();
        System.out.println("RF_PULSE_RELEASE ns=" + stamp);
        return 1;
    }

    private void stopping(ServerStoppingEvent event) {
        release();
        active = null;
        a = b = null;
    }

    private void sample(TickEvent.ServerTickEvent event) {
        var gate = active;
        if (gate == null || event.phase != TickEvent.Phase.END) return;
        if (++samples > 320 || gate.now() > TimeUnit.SECONDS.toNanos(16)) {
            release();
            active = null;
            System.err.println("RF_PULSE_FAILED incomplete observation");
            return;
        }
        var world = event.getServer().overworld();
        if (Thread.currentThread().getId() != gate.owner || !world.isLoaded(A) || !world.isLoaded(B)
                || world.getBlockEntity(A) != a || world.getBlockEntity(B) != b) {
            release();
            active = null;
            System.err.println("RF_PULSE_FAILED owner or furnace changed");
            return;
        }
        boolean held = gate.held && gate.release.getCount() != 0;
        // Only the owner can finish a ticket. A resumed worker alone cannot prove cancellation.
        var clock = RegionForge.engine().clocks.stats();
        long steps = clock.steps() - initial.steps(), committed = clock.committed() - initial.committed();
        long skipped = clock.skipped() - initial.skipped();
        boolean invalidated = rebound || a.isEmpty();
        boolean delivered = clock.pending() == 0 && clock.ready() == 0 && clock.running() == 0
                && committed == (invalidated ? 1 : 2) && skipped == (invalidated ? 1 : 0)
                && steps == (invalidated ? 12 : 13) && gate.finalFrame != invalidated;
        long stamp = gate.now();
        for (String line; (line = gate.events.poll()) != null; ) System.out.println(line);
        System.out.println("RF_PULSE_SAMPLE tick=" + world.getGameTime() + " ns=" + stamp
                + " held=" + (held ? 1 : 0) + slots(a, "a") + slots(b, "b")
                + " applied=" + RegionForge.engine().furnaces.applied() + " owner=" + Thread.currentThread().getId()
                + " pending=" + clock.pending() + " ready=" + clock.ready() + " running=" + clock.running()
                + " stepDelta=" + steps + " commitDelta=" + committed + " skipDelta=" + skipped);
        if (delivered && gate.release.getCount() == 0 && !gate.held && (a.isEmpty() || a.getItem(2).is(Items.IRON_INGOT))
                && b.getItem(2).is(Items.IRON_INGOT)) {
            if (++stable == 6) {
                active = null;
                System.out.println("RF_PULSE_COMPLETE");
            }
        } else stable = 0;
    }

    private static String slots(FurnaceBlockEntity oven, String side) {
        var tag = oven.saveWithoutMetadata();
        var input = oven.getItem(0);
        var output = oven.getItem(2);
        String prefix = " " + side;
        return prefix + "Cook=" + tag.getShort("CookTime") + prefix + "Burn=" + tag.getShort("BurnTime")
                + prefix + "Ore=" + (input.isEmpty() || input.is(Items.IRON_ORE) ? input.getCount() : -1)
                + prefix + "Fuel=" + oven.getItem(1).getCount()
                + prefix + "Iron=" + (output.isEmpty() || output.is(Items.IRON_INGOT) ? output.getCount() : -1);
    }
}

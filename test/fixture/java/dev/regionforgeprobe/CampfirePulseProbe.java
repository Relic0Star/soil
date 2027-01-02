package dev.regionforgeprobe;

import dev.regionforge.RegionForge;
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import dev.regionforge.core.CampfireCycle;
import dev.regionforge.core.IndependentRegions;
import dev.regionforge.runtime.CampfireClocks;
import java.nio.file.*;
import java.util.Arrays;
import java.util.concurrent.*;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;

/** Hold A after publishing 599. Observe the native cooking call and confirm its entities at END. */
public final class CampfirePulseProbe {
    private static final BlockPos A = new BlockPos(-380, 80, -380), B = new BlockPos(388, 80, 388);
    private static final Item[] INPUT = {Items.BEEF, Items.PORKCHOP, Items.CHICKEN, Items.COD,
            Items.SALMON, Items.RABBIT, Items.MUTTON, Items.POTATO};
    private static final Item[] OUTPUT = {Items.COOKED_BEEF, Items.COOKED_PORKCHOP, Items.COOKED_CHICKEN,
            Items.COOKED_COD, Items.COOKED_SALMON, Items.COOKED_RABBIT, Items.COOKED_MUTTON, Items.BAKED_POTATO};
    private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static volatile Gate active;
    private final ItemEntity[] drops = new ItemEntity[8];
    private CampfireBlockEntity a, b;
    private int warming = -1, stable, samples;
    private boolean withdrawn, rebound;

    // Only detached keys, timing and evidence cross the worker boundary.
    private static final class Gate {
        final long origin = System.nanoTime(), owner = Thread.currentThread().getId();
        final IndependentRegions.Key<?> a, b;
        final CountDownLatch release = new CountDownLatch(1);
        final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();
        volatile boolean held, resumed;
        volatile String failure;
        Gate(int size) {
            int ax = Math.floorDiv(A.getX() >> 4, size), bx = Math.floorDiv(B.getX() >> 4, size);
            a = new IndependentRegions.Key<>(Level.OVERWORLD, ax, ax);
            b = new IndependentRegions.Key<>(Level.OVERWORLD, bx, bx);
        }
        long now() { return System.nanoTime() - origin; }
    }

    CampfirePulseProbe() {
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener(this::commands);
        bus.addListener(this::sample);
        bus.addListener(EventPriority.LOWEST, this::join);
        bus.addListener(EventPriority.HIGHEST, (ServerStoppingEvent event) -> finish());
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfcamp").requires(s -> s.hasPermission(4))
                .then(Commands.literal("warm").executes(c -> warm(c.getSource().getServer())))
                .then(Commands.literal("arm").executes(c -> arm(c.getSource().getServer())))
                .then(Commands.literal("rebind").executes(c -> rebind(c.getSource().getServer(), false)))
                .then(Commands.literal("unload").executes(c -> rebind(c.getSource().getServer(), true)))
                .then(Commands.literal("withdraw").executes(c -> withdraw(c.getSource().getServer())))
                .then(Commands.literal("extinguish").executes(c -> light(c.getSource().getServer(), false)))
                .then(Commands.literal("release").executes(c -> release()))
                .then(Commands.literal("relight").executes(c -> light(c.getSource().getServer(), true))));
    }

    private boolean ready(MinecraftServer server) {
        var root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        var level = server.overworld();
        return server.isDedicatedServer() && Thread.currentThread() == server.getRunningThread()
                && root != null && root.toString().matches("rf-campfirepulse-[a-z0-9-]{1,30}")
                && Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS)
                && RegionForge.engine() != null && RegionForge.engine().campfires.enabled()
                && level.isLoaded(A) && level.isLoaded(B);
    }

    private int warm(MinecraftServer server) {
        if (warming != -1 || !ready(server)) return 0;
        warming = 2;
        for (int x : new int[]{-24, 24}) {
            RegionScheduler.submitIndependent(server, Level.OVERWORLD, x, x,
                    level -> 1, n -> n + 1, (level, n) -> {}).result().whenComplete((result, error) -> {
                if (error != null || result != RegionTask.Outcome.COMMITTED) System.err.println("RF_CAMP_FAILED warm");
                else if (--warming == 0) System.out.println("RF_CAMP_WARM");
            });
        }
        return 1;
    }

    private int arm(MinecraftServer server) {
        if (warming != 0 || a != null || !ready(server)) return 0;
        var level = server.overworld();
        if (!level.isEmptyBlock(A) || !level.isEmptyBlock(B)) return 0;
        a = seed(level, A, 0, 597);
        b = seed(level, B, 4, 588);
        active = new Gate(RegionForge.engine().settings.cellChunks());
        System.out.println("RF_CAMP_ARMED owner=" + active.owner);
        return 1;
    }

    private static CampfireBlockEntity seed(ServerLevel level, BlockPos pos, int base, int progress) {
        level.setBlock(pos, Blocks.CAMPFIRE.defaultBlockState().setValue(BlockStateProperties.LIT, true), 3);
        var fire = (CampfireBlockEntity) level.getBlockEntity(pos);
        for (int i = 0; i < 4; i++) {
            var stack = new ItemStack(INPUT[base + i]);
            int total = fire.getCookableRecipe(stack).orElseThrow().getCookingTime();
            if (total != 600 || !fire.placeFood(null, stack, total)) throw new IllegalStateException("RF_CAMP_FAILED recipe");
        }
        var tag = fire.saveWithoutMetadata();
        tag.putIntArray("CookingTimes", new int[]{progress, progress, progress - 3, progress - 6});
        fire.load(tag);
        fire.setChanged();
        return fire;
    }

    public static void published(IndependentRegions.Snapshot<?, ?> snapshot) {
        var gate = active;
        if (gate == null || !snapshot.attached() || !(snapshot.value() instanceof CampfireCycle cycle)) return;
        boolean first = gate.a.equals(snapshot.key());
        if (!first && !gate.b.equals(snapshot.key())) return;
        var thread = Thread.currentThread();
        if (thread.getId() == gate.owner || !thread.getName().startsWith("RegionForge-Clock-")) {
            gate.failure = "wrong worker";
            return;
        }
        String worker = " worker=" + thread.getId() + " thread=" + thread.getName();
        gate.events.add("RF_CAMP_FRAME side=" + (first ? "A" : "B") + " step=" + snapshot.ticks()
                + " progress=" + cycle.a() + " ns=" + gate.now() + worker);
        if (!first || snapshot.ticks() != 1 || cycle.mask() != 15 || cycle.a() != 599 || cycle.b() != 599
                || cycle.c() != 596 || cycle.d() != 593 || gate.release.getCount() == 0) return;
        gate.events.add("RF_CAMP_HELD ns=" + gate.now() + worker);
        gate.held = true;
        boolean resumed = false;
        try {
            resumed = gate.release.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            gate.held = false;
            gate.events.add("RF_CAMP_RESUMED ns=" + gate.now() + worker + " timeout=" + (resumed ? 0 : 1));
            if (!resumed) gate.failure = "release timed out or interrupted";
            gate.resumed = resumed;
        }
    }

    private boolean sameBoundary(ServerLevel level, ItemStack[] inputs) {
        if (a.isRemoved() || a.getLevel() != level || !a.getBlockPos().equals(A) || level.getBlockEntity(A) != a
                || level.getBlockEntity(B) != b || a.getBlockState() != level.getBlockState(A)
                || !a.getBlockState().getValue(BlockStateProperties.LIT) || inputs.length != 4 || a.getItems().size() != 4)
            return false;
        var tag = a.saveWithoutMetadata();
        if (!Arrays.equals(tag.getIntArray("CookingTimes"), new int[]{599, 599, 596, 593})
                || !Arrays.equals(tag.getIntArray("CookingTotalTimes"), new int[]{600, 600, 600, 600})) return false;
        for (int i = 0; i < 4; i++) {
            if (a.getItems().get(i) != inputs[i] || !inputs[i].is(INPUT[i]) || inputs[i].getCount() != 1
                    || drops[i] != null || !b.getItems().get(i).isEmpty() || !liveDrop(level, i + 4)) return false;
        }
        return true;
    }

    private int rebind(MinecraftServer server, boolean unload) {
        var gate = active;
        var level = server.overworld();
        if (gate == null || gate.failure != null || withdrawn || rebound || !ready(server)
                || Thread.currentThread().getId() != gate.owner || !RegionForge.engine().ownsTicks(level.getBlockTicks())
                || !gate.held || gate.release.getCount() == 0 || ((CampfireClocks.Attached) a).regionforge$fire() == null)
            return 0;
        var inputs = a.getItems().toArray(ItemStack[]::new);
        if (!sameBoundary(level, inputs)) return 0;
        rebound = true;
        // Isolate the Forge callback while keeping the chunk loaded and the same ticker in place.
        if (unload) a.onChunkUnloaded();
        else level.removeBlockEntity(A);
        boolean removed = a.isRemoved();
        a.reviveCaps();
        if (!unload) level.setBlockEntity(a);
        if (removed == unload || !sameBoundary(level, inputs) || !gate.held || gate.release.getCount() == 0) {
            gate.failure = "campfire rebind changed removal state, inputs or progress";
            return 0;
        }
        System.out.println("RF_CAMP_REBOUND ns=" + gate.now() + " tick=" + level.getGameTime()
                + " unload=" + (unload ? 1 : 0) + " owner=" + Thread.currentThread().getId());
        return 1;
    }

    private int withdraw(MinecraftServer server) {
        var gate = active;
        if (gate == null || withdrawn || rebound || !ready(server) || !gate.held || gate.release.getCount() == 0
                || server.overworld().getBlockEntity(A) != a || !a.getItems().get(0).is(INPUT[0])
                || !a.getItems().get(1).is(INPUT[1])) return 0;
        // Remove only the tied slots. The other two stacks must keep their identity.
        a.getItems().set(0, ItemStack.EMPTY);
        a.getItems().set(1, ItemStack.EMPTY);
        a.setChanged();
        withdrawn = true;
        System.out.println("RF_CAMP_WITHDRAWN ns=" + gate.now() + " tick=" + server.overworld().getGameTime());
        return 1;
    }

    private int light(MinecraftServer server, boolean lit) {
        var gate = active;
        if (gate == null || rebound || !ready(server) || (lit ? !gate.resumed : !gate.held || gate.release.getCount() == 0)) return 0;
        var level = server.overworld();
        if (level.getBlockEntity(A) != a || a.getBlockState().getValue(BlockStateProperties.LIT) == lit) return 0;
        if (!level.setBlock(A, a.getBlockState().setValue(BlockStateProperties.LIT, lit), 3)) return 0;
        System.out.println("RF_CAMP_" + (lit ? "RELIT" : "EXTINGUISHED") + " ns=" + gate.now() + " tick=" + level.getGameTime());
        return 1;
    }

    private int release() {
        var gate = active;
        if (gate == null || gate.release.getCount() == 0) return 0;
        long stamp = gate.now();
        gate.release.countDown();
        System.out.println("RF_CAMP_RELEASE ns=" + stamp);
        return 1;
    }

    private void finish() {
        release();
        active = null;
        a = b = null;
        Arrays.fill(drops, null);
        warming = -2;
    }

    private void join(EntityJoinLevelEvent event) {
        var gate = active;
        if (gate == null || !(event.getEntity() instanceof ItemEntity item)
                || !(event.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) return;
        if (!STACK.walk(frames -> frames.anyMatch(f -> f.getDeclaringClass() == CampfireBlockEntity.class
                && (f.getMethodName().equals("m_155306_") || f.getMethodName().equals("cookTick"))))) return;
        var thread = Thread.currentThread();
        if (thread.getName().startsWith("RegionForge-Clock-") || RegionForge.engine() == null
                || !RegionForge.engine().ownsTicks(level.getBlockTicks())) {
            gate.failure = "wrong drop owner";
            return;
        }
        var pos = item.blockPosition();
        int base = pos.equals(A) ? 0 : pos.equals(B) ? 4 : -1;
        if (base < 0) return;
        var stack = item.getItem();
        for (int i = base; i < base + 4; i++) {
            if (!stack.is(OUTPUT[i])) continue;
            if (drops[i] != null || stack.getCount() != 1) {
                gate.failure = "duplicate drop or invalid count";
                return;
            }
            drops[i] = item;
            gate.events.add("RF_CAMP_DROP side=" + (base == 0 ? "A" : "B") + " slot=" + (i - base)
                    + " id=" + BuiltInRegistries.ITEM.getKey(stack.getItem()) + " count=" + stack.getCount()
                    + " uuid=" + item.getUUID() + " tick=" + level.getGameTime() + " ns=" + gate.now()
                    + " writer=" + thread.getId() + " owns=1");
            return;
        }
        gate.failure = "unexpected native result";
    }

    private boolean liveDrop(ServerLevel level, int slot) {
        var drop = drops[slot];
        return drop != null && level.getEntity(drop.getUUID()) == drop && !drop.isRemoved()
                && drop.getItem().is(OUTPUT[slot]) && drop.getItem().getCount() == 1;
    }

    private String slots(ServerLevel level, CampfireBlockEntity fire, int base, String side) {
        int occupied = 0, present = 0;
        int[] progress = fire.saveWithoutMetadata().getIntArray("CookingTimes");
        var fields = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            var stack = fire.getItems().get(i);
            if (!stack.isEmpty()) {
                if (!stack.is(INPUT[base + i]) || stack.getCount() != 1) active.failure = "changed input";
                occupied |= 1 << i;
            }
            if (drops[base + i] != null) {
                if (!liveDrop(level, base + i)) active.failure = "unconfirmed or lost drop";
                else present |= 1 << i;
            }
            fields.append(side).append(i).append('=').append(progress[i]);
        }
        int expected = withdrawn && base == 0 ? 12 : 15;
        if ((occupied | present) != expected || (occupied & present) != 0) active.failure = "missing or duplicated slot";
        return fields + side + "Mask=" + occupied + side + "Drops=" + present;
    }

    private void sample(TickEvent.ServerTickEvent event) {
        var gate = active;
        if (gate == null || event.phase != TickEvent.Phase.END) return;
        var level = event.getServer().overworld();
        if (++samples > 320 || gate.now() > TimeUnit.SECONDS.toNanos(16)) gate.failure = "incomplete observation";
        if (Thread.currentThread().getId() != gate.owner || RegionForge.engine() == null
                || !RegionForge.engine().campfires.enabled() || !level.isLoaded(A) || !level.isLoaded(B)
                || level.getBlockEntity(A) != a || level.getBlockEntity(B) != b) gate.failure = "owner or campfire changed";
        if (gate.failure == null) {
            boolean held = gate.held && gate.release.getCount() != 0;
            long stamp = gate.now();
            String state = slots(level, a, 0, " a") + slots(level, b, 4, " b");
            for (String line; (line = gate.events.poll()) != null; ) System.out.println(line);
            System.out.println("RF_CAMP_SAMPLE tick=" + level.getGameTime() + " ns=" + stamp
                    + " held=" + (held ? 1 : 0) + " owner=" + Thread.currentThread().getId()
                    + " lit=" + (a.getBlockState().getValue(BlockStateProperties.LIT) ? 1 : 0) + state);
        }
        if (gate.failure != null) {
            finish();
            System.err.println("RF_CAMP_FAILED " + gate.failure);
        } else if (gate.resumed && a.getItems().stream().allMatch(ItemStack::isEmpty)
                && b.getItems().stream().allMatch(ItemStack::isEmpty)) {
            if (++stable == 6) {
                finish();
                System.out.println("RF_CAMP_COMPLETE");
            }
        } else stable = 0;
    }
}

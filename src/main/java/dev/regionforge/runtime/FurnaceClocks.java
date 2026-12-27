package dev.regionforge.runtime;

import dev.regionforge.RegionForge;
import dev.regionforge.api.RegionTask;
import dev.regionforge.core.*;
import dev.regionforge.mixin.FurnaceAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.registries.ForgeRegistries;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.*;

/**
 * A successful owner tick establishes a vanilla recipe and a bounded,
 * transition-free cooking window. Each regional clock advances an array of
 * detached windows. The real ticker validates its lease on every visit and
 * never waits. It falls through to vanilla on any mismatch or transition.
 */
public final class FurnaceClocks {
    private static final int LIMIT = 65_536;
    private final Engine engine;
    private final ConcurrentLinkedQueue<Request> incoming = new ConcurrentLinkedQueue<>();
    private final AtomicInteger scheduled = new AtomicInteger();
    private final Set<RegionTask> running = new HashSet<>(); // server thread only
    private final LongAdder applied = new LongAdder(), waiting = new LongAdder(), invalidated = new LongAdder();
    private final LongAdder batches = new LongAdder(), rejected = new LongAdder();
    private volatile Object epoch = new Object();

    public interface Attached {
        Lease regionforge$lease();
        void regionforge$lease(Lease lease);
    }

    /** Held only by the block entity. Never reachable from a clock worker. */
    public static final class Lease {
        private final Object epoch;
        private final RecipeManager recipes;
        private final BlockState state;
        private final ItemStack input, fuel, output;
        private final int inputCount, fuelCount, outputCount, total;
        private final CookWindow window;
        private int lit, progress, used;
        private long lastTime;

        private Lease(Object epoch, ServerLevel level, BlockState state, AbstractFurnaceBlockEntity furnace, FurnaceAccess f) {
            this.epoch = epoch;
            this.recipes = level.getRecipeManager();
            this.state = state;
            input = furnace.getItem(0);
            fuel = furnace.getItem(1);
            output = furnace.getItem(2);
            inputCount = input.getCount();
            fuelCount = fuel.getCount();
            outputCount = output.getCount();
            total = f.regionforge$total();
            lit = f.regionforge$lit();
            progress = f.regionforge$progress();
            lastTime = level.getGameTime();
            window = new CookWindow(lit, progress, total);
        }
        private boolean valid(Object epoch, ServerLevel world, BlockState state, AbstractFurnaceBlockEntity entity, FurnaceAccess f) {
            return this.epoch == epoch && this.state == state && recipes == world.getRecipeManager()
                    && !window.abandoned() && !entity.isRemoved() && entity.getLevel() == world
                    && lastTime + 1 == world.getGameTime() && lit == f.regionforge$lit()
                    && progress == f.regionforge$progress() && total == f.regionforge$total()
                    && same(entity.getItem(0), input, inputCount) && same(entity.getItem(1), fuel, fuelCount)
                    && same(entity.getItem(2), output, outputCount);
        }
        private static boolean same(ItemStack now, ItemStack saved, int count) {
            return now == saved && now.getCount() == count && !now.hasTag();
        }
    }

    private record Request(RegionMailbox.Location<ResourceKey<Level>> cell, CookWindow window) {}
    private static final class Frame implements RegionMailbox.Work<ResourceKey<Level>> {
        private final RegionMailbox.Location<ResourceKey<Level>> location;
        private final CookWindow[] windows;
        private final int duration;
        private Frame(RegionMailbox.Location<ResourceKey<Level>> location, List<CookWindow> windows) {
            this.location = location;
            this.windows = windows.toArray(CookWindow[]::new);
            int max = 0;
            for (var window : this.windows) max = Math.max(max, window.limit());
            duration = max;
        }
        public RegionMailbox.Location<ResourceKey<Level>> capture() { return location; }
        public void compute() { for (var window : windows) window.advance(); }
        public boolean commit() { return true; } // actual writes are polled only from the original real ticker
    }

    FurnaceClocks(Engine engine) { this.engine = engine; }

    public boolean enabled() {
        return engine.furnacePolicy();
    }

    public boolean consume(ServerLevel level, BlockState state, AbstractFurnaceBlockEntity entity, Attached holder) {
        var lease = holder.regionforge$lease();
        if (lease == null) return false;
        var access = (FurnaceAccess) entity;
        if (!enabled() || !engine.canClockMachine(level) || !lease.valid(epoch, level, state, entity, access)) {
            lease.window.abandon();
            holder.regionforge$lease(null);
            invalidated.increment();
            return false;
        }
        lease.lastTime = level.getGameTime();
        long published = lease.window.sample(lease.used);
        int progress = CookWindow.progress(published);
        if (progress == lease.progress) {
            waiting.increment();
            return true;
        }
        if (progress != lease.progress + 1 || CookWindow.lit(published) != lease.lit - 1)
            throw new IllegalStateException("Invalid furnace publication");
        access.regionforge$setLit(--lease.lit);
        access.regionforge$setProgress(++lease.progress);
        applied.increment();
        if (++lease.used == lease.window.limit()) holder.regionforge$lease(null);
        return true;
    }

    public void observe(ServerLevel level, BlockState state, AbstractFurnaceBlockEntity entity, Attached holder) {
        if (holder.regionforge$lease() != null || !enabled()) return;
        var f = (FurnaceAccess) entity;
        if (f.regionforge$lit() < 2 || f.regionforge$progress() < 1 || f.regionforge$total() < 3
                || f.regionforge$progress() >= f.regionforge$total() - 1 || !engine.canClockMachine(level)
                || entity.isRemoved() || entity.getLevel() != level || entity.getBlockState() != state) return;
        var type = entity.getClass();
        if (type != FurnaceBlockEntity.class && type != SmokerBlockEntity.class && type != BlastFurnaceBlockEntity.class) return;
        for (int i = 0; i < 3; i++) {
            var stack = entity.getItem(i);
            if (stack.hasTag()) return;
            if (!stack.isEmpty()) {
                var id = ForgeRegistries.ITEMS.getKey(stack.getItem());
                if (id == null || !id.getNamespace().equals("minecraft")) return;
            }
        }
        var recipe = f.regionforge$check().getRecipeFor(entity, level).orElse(null);
        if (recipe == null || (recipe.getClass() != SmeltingRecipe.class && recipe.getClass() != BlastingRecipe.class
                && recipe.getClass() != SmokingRecipe.class)) return;
        for (var ingredient : recipe.getIngredients()) if (ingredient.getClass() != Ingredient.class) return;
        if (scheduled.incrementAndGet() > LIMIT) {
            scheduled.decrementAndGet();
            rejected.increment();
            return;
        }
        var lease = new Lease(epoch, level, state, entity, f);
        int size = engine.settings.cellChunks();
        var pos = entity.getBlockPos();
        int x = Math.floorDiv(pos.getX() >> 4, size) * size;
        int z = Math.floorDiv(pos.getZ() >> 4, size) * size;
        var key = new RegionMailbox.Location<>(level.dimension(), x, z);
        incoming.add(new Request(key, lease.window));
        holder.regionforge$lease(lease);
    }

    void drain() {
        if (incoming.isEmpty()) return;
        Map<RegionMailbox.Location<ResourceKey<Level>>, List<CookWindow>> groups = new LinkedHashMap<>();
        Request request;
        while ((request = incoming.poll()) != null) {
            if (request.window.abandoned()) { scheduled.decrementAndGet(); continue; }
            groups.computeIfAbsent(request.cell, ignored -> new ArrayList<>()).add(request.window);
        }
        for (var group : groups.entrySet()) {
            var frame = new Frame(group.getKey(), group.getValue());
            var ticket = engine.clocks.submit(frame, frame.duration);
            running.add(ticket);
            batches.increment();
            ticket.result().whenComplete((outcome, error) -> {
                running.remove(ticket);
                scheduled.addAndGet(-frame.windows.length);
                if (outcome != RegionTask.Outcome.COMMITTED || error != null) {
                    for (var window : frame.windows) window.abandon();
                    if (error != null) RegionForge.LOG.error("Furnace clock failed, returning to the original ticker.", error);
                }
            });
        }
    }

    void invalidate() {
        epoch = new Object();
        Request r;
        while ((r = incoming.poll()) != null) {
            r.window.abandon();
            scheduled.decrementAndGet();
        }
        for (var task : running) task.cancel();
    }

    public long applied() { return applied.sum(); }
    public long batches() { return batches.sum(); }
    public String status() {
        return "independentFurnaces=" + enabled() + " cookWindows=" + scheduled.get() + " cookFrames=" + batches()
                + " cookSteps=" + applied() + " cookWaits=" + waiting.sum() + " cookInvalidations=" + invalidated.sum()
                + " cookRejected=" + rejected.sum();
    }
}

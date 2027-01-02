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
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.registries.ForgeRegistries;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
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
        AbstractCookingRecipe regionforge$takeMatch();
    }

    /** Held only by the block entity. Never reachable from a clock worker. */
    public static final class Lease {
        private final Object epoch;
        private final RecipeManager recipes;
        private final AbstractCookingRecipe recipe;
        private final BlockState state;
        private final ItemStack input, fuel, output, result;
        private final int inputCount, fuelCount, outputCount, resultCount, total;
        private final CookWindow window;
        private final Request request;
        private int lit, progress, used;
        private long lastTime;

        private Lease(Object epoch, ServerLevel level, BlockState state, AbstractFurnaceBlockEntity furnace,
                      FurnaceAccess f, AbstractCookingRecipe recipe, ItemStack result,
                      RegionMailbox.Location<ResourceKey<Level>> cell) {
            this.epoch = epoch;
            this.recipe = recipe;
            this.recipes = level.getRecipeManager();
            this.state = state;
            input = furnace.getItem(0);
            fuel = furnace.getItem(1);
            output = furnace.getItem(2);
            inputCount = input.getCount();
            fuelCount = fuel.getCount();
            outputCount = output.getCount();
            this.result = result;
            resultCount = result.getCount();
            total = f.regionforge$total();
            lit = f.regionforge$lit();
            progress = f.regionforge$progress();
            lastTime = level.getGameTime();
            window = new CookWindow(lit, progress, total);
            request = new Request(cell, window);
        }
        public void abandon() { request.release(true); }

        private boolean valid(Object epoch, ServerLevel world, BlockState state, AbstractFurnaceBlockEntity entity, FurnaceAccess f) {
            return this.epoch == epoch && this.state == state && recipes == world.getRecipeManager()
                    && recipes.byKey(recipe.getId()).orElse(null) == recipe
                    && same(recipe.getResultItem(world.registryAccess()), result, resultCount)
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

    private static final class Request {
        final RegionMailbox.Location<ResourceKey<Level>> cell;
        final CookWindow window;
        private Runnable retire;
        private boolean shorter;

        Request(RegionMailbox.Location<ResourceKey<Level>> cell, CookWindow window) {
            this.cell = cell;
            this.window = window;
        }

        synchronized boolean admit(Runnable retire, int duration) {
            if (!window.admit()) return false;
            this.retire = retire;
            shorter = window.steps() < duration;
            return true;
        }

        synchronized void release(boolean abandoned) {
            if (abandoned) window.abandon();
            var action = retire;
            retire = null;
            // A naturally finished longest window has already earned the frame's last step.
            if (action != null && (abandoned || shorter)) action.run();
        }
    }

    private static final class Frame implements RegionMailbox.Work<ResourceKey<Level>> {
        private final RegionMailbox.Location<ResourceKey<Level>> location;
        private final CookWindow[] windows;
        private final int duration;
        private List<Request> requests;
        private RegionTask ticket;

        private Frame(List<Request> requests) {
            this.requests = requests;
            location = requests.get(0).cell;
            windows = new CookWindow[requests.size()];
            int max = 0;
            for (int i = 0; i < windows.length; i++) {
                windows[i] = requests.get(i).window;
                max = Math.max(max, windows[i].steps());
            }
            duration = max;
        }
        public RegionMailbox.Location<ResourceKey<Level>> capture() {
            var handle = ticket;
            var live = new AtomicInteger(requests.size() + 1); // hold the frame open until all siblings have registered
            Runnable retire = () -> { if (live.decrementAndGet() == 0) handle.cancel(); };
            boolean active = false;
            for (var request : requests) {
                if (request.admit(retire, duration)) active = true;
                else live.decrementAndGet();
            }
            requests = null;
            ticket = null;
            if (active) retire.run();
            return active ? location : null;
        }
        public void compute() { for (var window : windows) window.advance(); }
        public boolean commit() { return true; } // actual writes are polled only from the original real ticker
    }

    FurnaceClocks(Engine engine) { this.engine = engine; }

    public boolean enabled() {
        return engine.furnacePolicy();
    }

    private boolean fallback(Attached holder, Lease lease) {
        lease.abandon();
        holder.regionforge$lease(null);
        invalidated.increment();
        return false;
    }

    public boolean consume(ServerLevel level, BlockState state, AbstractFurnaceBlockEntity entity, Attached holder) {
        var lease = holder.regionforge$lease();
        if (lease == null) return false;
        // The frame missed admission for this tick. Let vanilla progress
        // until the stale frame retires. An admitted, blocked region still
        // owns its normal isolated clock.
        if (lease.epoch == epoch && lease.window.bypassQueued()) return false;
        var access = (FurnaceAccess) entity;
        if (!enabled() || !engine.canClockMachine(level) || !lease.valid(epoch, level, state, entity, access))
            return fallback(holder, lease);
        lease.lastTime = level.getGameTime();
        // Only a later owner visit may use the signal, even if the clock is ahead.
        // Fall through to the original Forge tick for the inventory change.
        if (lease.used == lease.window.limit() && lease.window.recipeDue()) {
            lease.request.release(false);
            holder.regionforge$lease(null);
            return false;
        }
        long published = lease.window.sample(lease.used);
        int progress = CookWindow.progress(published);
        if (progress == lease.progress) {
            waiting.increment();
            return true;
        }
        if (progress != lease.progress + 1 || CookWindow.lit(published) != lease.lit - 1)
            throw new IllegalStateException("Invalid furnace publication");
        // Never load a chunk or create a replacement block entity to persist a step.
        var pos = entity.getBlockPos();
        int x = pos.getX() >> 4, z = pos.getZ() >> 4;
        LevelChunk chunk;
        try { chunk = level.getChunkSource().getChunkNow(x, z); }
        catch (CancellationException | CompletionException unavailable) { return fallback(holder, lease); }
        if (chunk == null || chunk.getLevel() != level || chunk.getPos().x != x || chunk.getPos().z != z
                || chunk.getBlockEntities().get(pos) != entity) return fallback(holder, lease);
        access.regionforge$setLit(--lease.lit);
        access.regionforge$setProgress(++lease.progress);
        // A flush can clear the dirty flag mid-recipe. Counters alone need no comparator update.
        if (!chunk.isUnsaved()) chunk.setUnsaved(true);
        applied.increment();
        OperationHooks.clock(engine, level, Compatibility.Feature.FURNACES, entity);
        if (++lease.used == lease.window.steps()) {
            lease.request.release(false);
            holder.regionforge$lease(null);
        }
        return true;
    }

    public void observe(ServerLevel level, BlockState state, AbstractFurnaceBlockEntity entity, Attached holder,
                        AbstractCookingRecipe recipe) {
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
        if (recipe.getClass() != SmeltingRecipe.class && recipe.getClass() != BlastingRecipe.class
                && recipe.getClass() != SmokingRecipe.class) return;
        if (level.getRecipeManager().byKey(recipe.getId()).orElse(null) != recipe) return;
        for (var ingredient : recipe.getIngredients()) if (ingredient.getClass() != Ingredient.class) return;
        // RecipeManager can retain a recipe whose mutable result changes in place.
        // Never invoke assemble or rerun matches here.
        var result = recipe.getResultItem(level.registryAccess());
        if (result.isEmpty() || result.hasTag()) return;
        var resultId = ForgeRegistries.ITEMS.getKey(result.getItem());
        if (resultId == null || !resultId.getNamespace().equals("minecraft")) return;
        if (scheduled.incrementAndGet() > LIMIT) {
            scheduled.decrementAndGet();
            rejected.increment();
            return;
        }
        Lease lease;
        try {
            int size = engine.settings.cellChunks();
            var pos = entity.getBlockPos();
            int x = Math.floorDiv(pos.getX() >> 4, size) * size;
            int z = Math.floorDiv(pos.getZ() >> 4, size) * size;
            var key = new RegionMailbox.Location<>(level.dimension(), x, z);
            lease = new Lease(epoch, level, state, entity, f, recipe, result, key);
            incoming.add(lease.request);
        } catch (Throwable failure) {
            scheduled.decrementAndGet();
            throw failure;
        }
        holder.regionforge$lease(lease);
    }

    void drain() {
        if (incoming.isEmpty()) return;
        Map<RegionMailbox.Location<ResourceKey<Level>>, List<Request>> groups = new LinkedHashMap<>();
        Request pending = null;
        try {
            while ((pending = incoming.poll()) != null) {
                if (pending.window.abandoned()) {
                    pending.window.abandon();
                    scheduled.decrementAndGet();
                } else groups.computeIfAbsent(pending.cell, ignored -> new ArrayList<>()).add(pending);
                pending = null;
            }
            for (var it = groups.values().iterator(); it.hasNext();) {
                var requests = it.next();
                var frame = new Frame(requests);
                var ticket = engine.clocks.submit(frame, frame.duration);
                try {
                    frame.ticket = ticket;
                    running.add(ticket);
                    ticket.result().whenComplete((outcome, error) -> {
                        running.remove(ticket);
                        scheduled.addAndGet(-requests.size());
                        boolean failed = outcome != RegionTask.Outcome.COMMITTED || error != null;
                        for (var request : requests) request.release(failed);
                        if (error != null) RegionForge.LOG.error("Furnace clock failed, returning to the original ticker.", error);
                    });
                } catch (Throwable failure) {
                    running.remove(ticket);
                    ticket.cancel();
                    throw failure;
                }
                it.remove(); // completion now owns this group's reservations, including immediate rejection
                batches.increment();
            }
        } catch (Throwable failure) {
            if (pending != null) {
                pending.window.abandon();
                scheduled.decrementAndGet();
            }
            for (var requests : groups.values()) {
                for (var request : requests) request.window.abandon();
                scheduled.addAndGet(-requests.size());
            }
            throw failure;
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

package dev.regionforge.runtime;

import dev.regionforge.core.*;
import dev.regionforge.mixin.CampfireAccess;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.*;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Dedicated ownership of a cooking interval by a region clock. The scheduler
 * sees only a CampfireCycle. Level threads publish and consume at real block
 * entity boundaries. Drops, recipe completion, cooling and dirty notifications
 * remain on the vanilla level owner. No chunk tickets and no sidecar save.
 */
public final class CampfireClocks {
    public interface Attached {
        Lease regionforge$fire();
        void regionforge$fire(Lease lease);
    }
    private static final int CAPACITY = 4096;
    private final Engine engine;
    private final ConcurrentLinkedQueue<Lease> incoming = new ConcurrentLinkedQueue<>();
    private final Set<Lease> active = new LinkedHashSet<>();
    private final AtomicInteger reserved = new AtomicInteger();
    private final LongAdder applied = new LongAdder(), waiting = new LongAdder(), stale = new LongAdder();
    private final LongAdder rejected = new LongAdder(), bound = new LongAdder();
    private volatile Object epoch = new Object();

    /** Only accessed by a level owner, or on the server thread between level barriers. */
    public static final class Lease {
        final Object epoch;
        final BlockState state;
        final RegionMailbox.Location<ResourceKey<Level>> position;
        final int[] target;
        final ItemStack[] input = new ItemStack[4];
        final int[] count = new int[4];
        long lastTime;
        CampfireCycle applied;
        IndependentRegions<ResourceKey<Level>>.Resident<CampfireCycle> clock;
        boolean visited, retired;

        Lease(Object epoch, ServerLevel level, BlockState state, CampfireBlockEntity fire,
              CampfireAccess slots, CampfireCycle initial) {
            this.epoch = epoch;
            this.state = state;
            var pos = fire.getBlockPos();
            position = new RegionMailbox.Location<>(level.dimension(), pos.getX() >> 4, pos.getZ() >> 4);
            target = slots.regionforge$times().clone();
            applied = initial;
            lastTime = level.getGameTime();
            for (int i=0;i<4;i++) {
                input[i]=slots.regionforge$items().get(i);
                count[i]=input[i].getCount();
            }
        }

        public void abandon() { retired = true; }

        boolean valid(Object epoch, ServerLevel level, BlockState state, CampfireBlockEntity fire, CampfireAccess slots) {
            if (this.epoch != epoch || retired || this.state != state
                    || fire.isRemoved() || fire.getLevel() != level || fire.getBlockState() != state
                    || level.getGameTime() != lastTime+1 || !Arrays.equals(target,slots.regionforge$times())) return false;
            for (int i=0;i<4;i++) {
                var stack = slots.regionforge$items().get(i);
                if (input[i] != stack || count[i] != stack.getCount() || stack.hasTag()
                        || applied.value(i) != slots.regionforge$progress()[i]) return false;
            }
            return true;
        }
    }

    CampfireClocks(Engine engine) { this.engine = engine; }

    public boolean enabled() {
        return engine.campfirePolicy();
    }

    public void observe(ServerLevel level, BlockState state, CampfireBlockEntity fire, Attached holder) {
        if (holder.regionforge$fire() != null || !enabled() || fire.getClass() != CampfireBlockEntity.class
                || fire.isRemoved() || fire.getLevel() != level || fire.getBlockState() != state
                || (!state.is(Blocks.CAMPFIRE) && !state.is(Blocks.SOUL_CAMPFIRE))
                || !engine.canClockMachine(level)) return;
        var slots = (CampfireAccess) fire;
        if (slots.regionforge$items().size() != 4) return;
        int mask = 0;
        for (int i=0;i<4;i++) {
            var stack = slots.regionforge$items().get(i);
            if (stack.hasTag()) return;
            if (!stack.isEmpty()) mask |= 1 << i;
        }
        if (mask == 0) return;
        var initial = CampfireCycle.begin(slots.regionforge$progress(), slots.regionforge$times(), mask);
        if (initial == null) return;
        if (reserved.incrementAndGet() > CAPACITY) {
            reserved.decrementAndGet();
            rejected.increment();
            return;
        }
        Lease lease = null;
        try {
            lease = new Lease(epoch,level,state,fire,slots,initial);
            holder.regionforge$fire(lease);
            incoming.add(lease);
        } catch (Throwable failure) {
            reserved.decrementAndGet();
            if (lease != null && holder.regionforge$fire() == lease) holder.regionforge$fire(null);
            throw failure;
        }
    }

    public boolean consume(ServerLevel level, BlockState state, CampfireBlockEntity fire, Attached holder) {
        var old = holder.regionforge$fire();
        if (old == null) return false;
        var slots = (CampfireAccess) fire;
        var snapshot = old.clock == null ? null : old.clock.snapshot();
        if (!enabled() || !engine.canClockMachine(level) || !old.valid(epoch,level,state,fire,slots)
                || snapshot == null || !snapshot.attached()) {
            old.abandon();
            holder.regionforge$fire(null);
            stale.increment();
            return false;
        }
        old.visited = true;
        old.lastTime = level.getGameTime();
        if (old.applied.handoffDue(snapshot.ticks())) {
            old.abandon();
            holder.regionforge$fire(null);
            return false;
        }
        var publication = snapshot.value();
        if (publication.steps() == old.applied.steps()) {
            waiting.increment();
            return true;
        }
        // At most one validated step per real visit. No burst of item drops or
        // of neighbour updates when a level resumes after a pause.
        var next = publication.steps() == old.applied.steps()+1 ? publication : old.applied.advance();
        for (int i=0;i<4;i++) slots.regionforge$progress()[i] = next.value(i);
        old.applied = next;
        applied.increment();
        OperationHooks.clock(engine, level, Compatibility.Feature.CAMPFIRES, fire);
        fire.setChanged();
        return true;
    }

    private void retire(Lease lease) {
        lease.abandon();
        if (lease.clock != null) {
            lease.clock.close();
            lease.clock = null;
        }
        reserved.decrementAndGet();
    }

    void drain() {
        for (var it=active.iterator();it.hasNext();) {
            var lease=it.next();
            if (lease.retired || !lease.visited || !enabled()) {
                it.remove();
                retire(lease);
            } else lease.visited = false;
        }
        Lease lease;
        while ((lease=incoming.poll()) != null) {
            if (!lease.retired && enabled() && lease.epoch==epoch) {
                try {
                    lease.clock = engine.clocks.attach(lease.position,lease.applied,CampfireCycle::advance).orElse(null);
                    if (lease.clock != null) {
                        active.add(lease);
                        bound.increment();
                        continue;
                    }
                } catch (Throwable failure) {
                    active.remove(lease);
                    retire(lease);
                    throw failure;
                }
                rejected.increment();
            }
            retire(lease);
        }
    }

    void invalidate() {
        epoch = new Object();
        Lease lease;
        while ((lease=incoming.poll())!=null) retire(lease);
        active.forEach(this::retire);
        active.clear();
    }

    String status() {
        return "campfireClocks=" + enabled() + " campfireActive=" + reserved.get() + " campfireBound=" + bound.sum()
                + " campfireSteps=" + applied.sum() + " campfireWaits=" + waiting.sum()
                + " campfireInvalid=" + stale.sum() + " campfireRejected=" + rejected.sum();
    }
}

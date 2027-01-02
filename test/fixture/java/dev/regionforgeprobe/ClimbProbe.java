package dev.regionforgeprobe;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

/** Invoke the original movement helpers inside real animal ticks. Both blocks
 * are modded so the first and second jump-factor lookups can be distinguished. */
final class ClimbProbe {
    private enum Layout { SUPPORT, FEET, SIDE, SIDE_FULL }
    private volatile Round active;

    private static final class Calls {
        final AtomicInteger count = new AtomicInteger(), wrong = new AtomicInteger();
        void note(Round r) {
            count.incrementAndGet();
            if (Thread.currentThread() != r.owner) wrong.incrementAndGet();
        }
        String report(String name) { return " " + name + "=" + count + " " + name + "Wrong=" + wrong; }
    }

    private static final class Round {
        final Layout layout;
        final Thread owner = Thread.currentThread();
        final Set<UUID> seen = ConcurrentHashMap.newKeySet();
        final AtomicInteger done = new AtomicInteger(), workers = new AtomicInteger(), errors = new AtomicInteger();
        final Calls ladders = new Calls(), scaffolds = new Calls(), feet = new Calls(), below = new Calls(), jumps = new Calls();
        final Method clamp, jump;
        Round(Layout layout) {
            this.layout = layout;
            try {
                clamp = LivingEntity.class.getDeclaredMethod("m_21297_", Vec3.class);
                jump = LivingEntity.class.getDeclaredMethod("m_6135_");
                clamp.setAccessible(true);
                jump.setAccessible(true);
            } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
        }
    }

    private final class Surface extends Block {
        private final boolean ladder;
        Surface(boolean ladder) {
            super(ladder ? Properties.of().noCollission() : Properties.of());
            this.ladder = ladder;
        }
        @Override public boolean isLadder(BlockState state, LevelReader world, BlockPos pos, LivingEntity entity) {
            var r = active;
            if (r != null && ladder && marked(entity)) r.ladders.note(r);
            return ladder;
        }
        @Override public boolean isScaffolding(BlockState state, LevelReader world, BlockPos pos, LivingEntity entity) {
            var r = active;
            if (r != null && ladder && marked(entity)) r.scaffolds.note(r);
            return ladder;
        }
        @Override public float getJumpFactor() {
            var r = active;
            if (r != null) (ladder ? r.feet : r.below).note(r);
            if (!ladder) return 1.25F;
            return r != null && r.layout == Layout.FEET ? .75F : 1.0F;
        }
    }

    @SuppressWarnings("removal")
    ClimbProbe() {
        var blocks = DeferredRegister.create(ForgeRegistries.BLOCKS, "regionforgeprobe");
        blocks.register("climb_screen", () -> new Surface(true));
        blocks.register("jump_pad", () -> new Surface(false));
        blocks.register(FMLJavaModLoadingContext.get().getModEventBus());
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::tick);
        MinecraftForge.EVENT_BUS.addListener(this::jumped);
    }
    private static boolean marked(LivingEntity e) {
        return e instanceof Cow && e.getTags().contains("rf_climb");
    }
    private void jumped(LivingEvent.LivingJumpEvent event) {
        var r = active;
        if (r != null && marked(event.getEntity())) r.jumps.note(r);
    }
    private void tick(LivingEvent.LivingTickEvent event) {
        var r = active;
        var cow = event.getEntity();
        if (r == null || !marked(cow) || !r.seen.add(cow.getUUID())) return;
        if (Thread.currentThread().getName().startsWith("RegionForge-Region-")) r.workers.incrementAndGet();
        var before = cow.getDeltaMovement();
        try {
            var clamped = (Vec3) r.clamp.invoke(cow, new Vec3(.4, -.5, .1));
            boolean climbing = r.layout != Layout.SIDE;
            var expected = r.layout == Layout.SIDE_FULL ? cow.blockPosition().east() : cow.blockPosition();
            var found = cow.getLastClimbablePos();
            if (!(Math.abs(clamped.x - (climbing ? .15 : .4)) <= 1e-6
                    && Math.abs(clamped.y - (climbing ? -.15 : -.5)) <= 1e-6 && clamped.z == .1)
                    || (climbing ? !expected.equals(found.orElse(null)) : found.isPresent())) r.errors.incrementAndGet();
            r.jump.invoke(cow);
            double velocity = r.layout == Layout.FEET ? .315 : .525;
            if (!(Math.abs(cow.getDeltaMovement().y - velocity) <= 1e-6)) r.errors.incrementAndGet();
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
        finally { cow.setDeltaMovement(before); }
        r.done.incrementAndGet();
    }
    private int start(Layout layout) {
        active = new Round(layout);
        return 1;
    }
    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfclimb").requires(src -> src.hasPermission(4))
                .then(Commands.literal("start").executes(ctx -> start(Layout.SUPPORT))
                        .then(Commands.literal("feet").executes(ctx -> start(Layout.FEET)))
                        .then(Commands.literal("side").executes(ctx -> start(Layout.SIDE)))
                        .then(Commands.literal("side-full").executes(ctx -> start(Layout.SIDE_FULL))))
                .then(Commands.literal("report").executes(ctx -> {
                    var r = active;
                    if (r == null) return 0;
                    System.out.println("RF_CLIMB_RESULT completed=" + r.done + " workerTests=" + r.workers
                            + " layout=" + r.layout + " valueErrors=" + r.errors
                            + r.ladders.report("ladders") + r.scaffolds.report("scaffolds")
                            + r.feet.report("feet") + r.below.report("below") + r.jumps.report("jumps"));
                    return 1;
                })));
    }
}

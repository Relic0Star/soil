package dev.regionforgeprobe;

import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.DirectionalPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.*;
import java.util.*;

/** Observe the actual Forge block callbacks at a small subset of the physics fixture's landings. */
@SuppressWarnings({"deprecation", "removal"})
final class FallingProbe {
    private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private final RegistryObject<Block> gap, base, target;
    private volatile Watch watch;

    private static final class Watch {
        final Thread owner = Thread.currentThread();
        final Set<BlockPlaceContext> pending = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<BlockPos> sites = new HashSet<>();
        int starts, supports, contexts, replacements, pairErrors, wrongOwner;
        void check() { if (Thread.currentThread() != owner) wrongOwner++; }
    }

    private final class Support extends Block {
        private final boolean pass;
        Support(boolean pass) {
            super(pass ? Properties.of().noCollission().replaceable() : Properties.copy(Blocks.GLASS));
            this.pass = pass;
        }
        @Override protected boolean isAir(BlockState state) {
            var w = watch;
            // isAir is also queried during unrelated chunk and movement work.
            // Count only FallingBlock.isFree(BlockState), in named or SRG code.
            if (w != null && STACK.walk(frames -> frames.limit(8).anyMatch(f ->
                    f.getDeclaringClass() == FallingBlock.class && f.getMethodType().returnType() == boolean.class))) {
                synchronized (w) {
                    w.check();
                    if (pass) w.starts++; else w.supports++;
                }
            }
            return super.isAir(state);
        }
    }

    private final class Target extends Block {
        Target() { super(Properties.of().noCollission().replaceable()); }
        @Override public boolean canBeReplaced(BlockState state, BlockPlaceContext context) {
            var w = watch;
            if (w == null || !(context instanceof DirectionalPlaceContext)) return super.canBeReplaced(state, context);
            boolean constructing = STACK.walk(frames -> frames.limit(8).anyMatch(f ->
                    f.getDeclaringClass() == BlockPlaceContext.class && f.getMethodName().equals("<init>")));
            synchronized (w) {
                w.check();
                if (constructing) {
                    w.contexts++;
                    if (!w.pending.add(context)) w.pairErrors++;
                } else {
                    w.replacements++;
                    if (!w.pending.remove(context) || !w.sites.add(context.getClickedPos().immutable())) w.pairErrors++;
                }
            }
            // Reusing the constructor's result would prevent the sand from landing.
            return !constructing;
        }
    }

    FallingProbe() {
        var blocks = DeferredRegister.create(ForgeRegistries.BLOCKS, "regionforgeprobe");
        gap = blocks.register("fall_gap", () -> new Support(true));
        base = blocks.register("fall_base", () -> new Support(false));
        target = blocks.register("fall_target", Target::new);
        blocks.register(FMLJavaModLoadingContext.get().getModEventBus());
        MinecraftForge.EVENT_BUS.addListener(this::commands);
    }
    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rffalling").requires(src -> src.hasPermission(4))
                .then(Commands.literal("start").executes(ctx -> start(ctx.getSource().getServer().overworld())))
                .then(Commands.literal("report").executes(ctx -> report())));
    }
    private int start(ServerLevel level) {
        for (int z : new int[]{-384,384}) for (int x : new int[]{-384,384})
            for (int i : new int[]{3,11}) for (int j : new int[]{3,11}) {
                var pos = new BlockPos(x+i,70,z+j);
                if (!level.getBlockState(pos).is(Blocks.GLASS) || !level.isEmptyBlock(pos.above())
                        || !level.isEmptyBlock(pos.above(14))) throw new IllegalStateException("Physics fixture not ready");
                level.setBlock(pos,base.get().defaultBlockState(),Block.UPDATE_CLIENTS);
                level.setBlock(pos.above(),target.get().defaultBlockState(),Block.UPDATE_CLIENTS);
                level.setBlock(pos.above(14),gap.get().defaultBlockState(),Block.UPDATE_CLIENTS);
            }
        watch = new Watch();
        return 1;
    }
    private int report() {
        var w = Objects.requireNonNull(watch);
        watch = null;
        synchronized (w) {
            System.out.println("RF_FALLING_RESULT starts="+w.starts+" supports="+w.supports+" contexts="+w.contexts
                    +" replacements="+w.replacements+" sites="+w.sites.size()+" pairErrors="+(w.pairErrors+w.pending.size())
                    +" wrongOwner="+w.wrongOwner);
        }
        return 1;
    }
}

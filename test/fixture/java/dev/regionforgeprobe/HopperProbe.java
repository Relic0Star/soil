package dev.regionforgeprobe;

import net.minecraft.commands.Commands;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.ComparatorBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;

/** Real Forge ItemStack capability attachment, without supplying a capability. */
final class HopperProbe {
    private final List<BlockPos> cells = new ArrayList<>();
    private final Set<String> threads = ConcurrentHashMap.newKeySet();
    private final AtomicInteger copies = new AtomicInteger(), inside = new AtomicInteger(), overlap = new AtomicInteger();
    private volatile boolean running;
    private boolean measure;
    private final List<Long> arrivals = new ArrayList<>();
    private int invalid;

    HopperProbe() {
        for (int x : new int[]{-384,384}) for (int z : new int[]{-384,384})
            for (int i=2;i<=12;i+=2) for (int j=2;j<=12;j+=2) cells.add(new BlockPos(x+i,79,z+j));
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::frame);
        MinecraftForge.EVENT_BUS.addGenericListener(ItemStack.class,this::attach);
    }

    private void attach(AttachCapabilitiesEvent<ItemStack> e) {
        if (!running || e.getObject().getItem()!=Items.GOLD_NUGGET) return;
        threads.add(Thread.currentThread().getName());
        overlap.accumulateAndGet(inside.incrementAndGet(), Math::max);
        try { if (copies.incrementAndGet()<=30) LockSupport.parkNanos(250_000L); }
        finally { inside.decrementAndGet(); }
    }

    private void commands(RegisterCommandsEvent event) {
        var cmd = Commands.literal("rfhopper").requires(s -> s.hasPermission(4));
        for (String op : List.of("build","lock","unlock","report"))
            cmd.then(Commands.literal(op).executes(ctx -> act(ctx.getSource().getServer().overworld(), op)));
        event.getDispatcher().register(cmd);
    }

    private int act(ServerLevel level, String op) {
        if (op.equals("report")) return report(level);
        running = false;
        measure = op.equals("build");
        for (var p : cells) {
            if (measure) {
                level.setBlock(p.below(), Blocks.BARREL.defaultBlockState(),3);
                level.setBlock(p.above(), Blocks.BARREL.defaultBlockState(),3);
                level.setBlock(p, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING,Direction.DOWN),3);
                if ((p.getZ()&15)==12) {
                    level.setBlock(p.below(2).south(), Blocks.STONE.defaultBlockState(),3);
                    level.setBlock(p.below().south(),Blocks.COMPARATOR.defaultBlockState()
                            .setValue(BlockStateProperties.HORIZONTAL_FACING,Direction.NORTH),3);
                }
            } else level.setBlock(p.west(),(op.equals("lock") ? Blocks.REDSTONE_BLOCK : Blocks.AIR).defaultBlockState(),3);
            if (!op.equals("unlock")) ((Container)level.getBlockEntity(p.above())).setItem(0,new ItemStack(Items.GOLD_NUGGET,measure?8:1));
        }
        running = true;
        return 1;
    }

    private int items(ServerLevel level, BlockPos p) {
        if (!(level.getBlockEntity(p) instanceof Container c)) { invalid++; return 0; }
        int count=0;
        for (int i=0;i<c.getContainerSize();i++) {
            var stack = c.getItem(i);
            if (stack.isEmpty()) continue;
            if (!stack.is(Items.GOLD_NUGGET)) invalid++;
            count+=stack.getCount();
        }
        return count;
    }
    private void frame(TickEvent.ServerTickEvent event) {
        if (event.phase!=TickEvent.Phase.END || !measure) return;
        var level=event.getServer().overworld();
        int last=-1;
        for (var p : cells) {
            int output=items(level,p.below());
            if (last>=0 && last!=output) invalid++;
            last=output;
            if (items(level,p.above())+items(level,p)+output!=8) invalid++;
        }
        if (last>arrivals.size()) {
            if (last!=arrivals.size()+1) invalid++;
            long t=level.getGameTime();
            if (!arrivals.isEmpty() && t-arrivals.get(arrivals.size()-1)!=8) invalid++;
            arrivals.add(t);
        }
        if (last==8) measure=false;
    }
    private int report(ServerLevel level) {
        int source=0, moving=0, output=0, comparators=0, locked=0;
        for (var p : cells) {
            source+=items(level,p.above());
            moving+=items(level,p);
            output+=items(level,p.below());
            if (!level.getBlockState(p).getValue(HopperBlock.ENABLED)) locked++;
            if ((p.getZ()&15)==12 && level.getBlockEntity(p.below().south()) instanceof ComparatorBlockEntity c
                    && c.getOutputSignal()==1) comparators++;
        }
        System.out.println("RF_HOPPER_RESULT source="+source+" moving="+moving+" output="+output+" comparators="+comparators
                +" locked="+locked+" invalid="+invalid+" copies="+copies+" overlap="+overlap+" stages="+arrivals.size()
                +" times="+arrivals+" threads="+new TreeSet<>(threads));
        return 1;
    }
}

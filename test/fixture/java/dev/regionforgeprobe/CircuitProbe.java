package dev.regionforgeprobe;

import net.minecraft.commands.Commands;
import net.minecraft.core.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;

/** Input queried by a real repeater. All signal outputs go through vanilla dust and lamps. */
@SuppressWarnings({"deprecation","removal"})
final class CircuitProbe {
    private final List<BlockPos> origins = new ArrayList<>();
    private final RegistryObject<Block> source;
    private final Set<String> readers = ConcurrentHashMap.newKeySet();
    private final AtomicInteger reads = new AtomicInteger(), peak = new AtomicInteger(), bad = new AtomicInteger();
    private final AtomicInteger changes = new AtomicInteger();
    private final Map<Level,AtomicInteger> active = new ConcurrentHashMap<>();
    private long start;
    private String pattern = "none";
    private int frames, wrong;
    private String first = "-";

    private final class Source extends Block {
        Source() { super(Properties.of().noOcclusion()); }
        @Override public boolean isSignalSource(BlockState state) { return true; }
        @Override public int getSignal(BlockState state, BlockGetter world, BlockPos pos, Direction dir) {
            if (world instanceof ServerLevel level && Thread.currentThread().getName().startsWith("RegionForge-Region-")) {
                readers.add(Thread.currentThread().getName());
                var count = active.computeIfAbsent(level, ignored -> new AtomicInteger());
                peak.accumulateAndGet(count.incrementAndGet(), Math::max);
                try { if (reads.incrementAndGet()<=100) LockSupport.parkNanos(250_000L); }
                finally { count.decrementAndGet(); }
            }
            return 15;
        }
    }

    CircuitProbe() {
        var registry = DeferredRegister.create(ForgeRegistries.BLOCKS, "regionforgeprobe");
        source = registry.register("signal", Source::new);
        registry.register(FMLJavaModLoadingContext.get().getModEventBus());
        for (int x : new int[]{-384,384}) for (int z : new int[]{-384,384})
            for (int i=1;i<=13;i+=2) for (int j=1;j<=11;j+=5) origins.add(new BlockPos(x+i,99,z+j));
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::frame);
        MinecraftForge.EVENT_BUS.addListener(this::neighborNotify);
    }

    private void commands(RegisterCommandsEvent event) {
        var command = Commands.literal("rfcircuit").requires(s -> s.hasPermission(4));
        for (String op : List.of("repeaters","observers","on","off","pulse","report"))
            command.then(Commands.literal(op).executes(ctx -> run(ctx.getSource().getServer(),op)));
        event.getDispatcher().register(command);
    }

    private void neighborNotify(BlockEvent.NeighborNotifyEvent event) {
        var pos = event.getPos();
        if (pos.getY()!=99 || Math.abs(pos.getX())<360 || Math.abs(pos.getZ())<360) return;
        changes.incrementAndGet();
        if (Thread.currentThread().getName().startsWith("RegionForge-Region-")) bad.incrementAndGet();
    }

    private int run(MinecraftServer server, String op) {
        if (op.equals("report")) return report(server);
        boolean prepare = op.equals("repeaters") || op.equals("observers");
        pattern = prepare ? "none" : op;
        frames = wrong = 0;
        first = "-";
        start = server.overworld().getGameTime();
        for (var level : server.getAllLevels()) for (var p : origins) {
            if (prepare) {
                for (int i=0;i<=3;i++) level.setBlock(p.south(i), Blocks.AIR.defaultBlockState(),3);
                var gate = op.equals("repeaters") ? Blocks.REPEATER : Blocks.OBSERVER;
                level.setBlock(p.south(), gate.defaultBlockState().setValue(op.equals("repeaters")
                        ? BlockStateProperties.HORIZONTAL_FACING : BlockStateProperties.FACING,Direction.NORTH),3);
                level.setBlock(p.south(2), Blocks.REDSTONE_WIRE.defaultBlockState()
                        .setValue(RedStoneWireBlock.NORTH,RedstoneSide.SIDE)
                        .setValue(RedStoneWireBlock.SOUTH,RedstoneSide.SIDE),3);
                level.setBlock(p.south(3), Blocks.REDSTONE_LAMP.defaultBlockState(),3);
            } else {
                var input = op.equals("off") ? Blocks.AIR : source.get();
                level.setBlock(p, input.defaultBlockState(),3);
            }
        }
        return 1;
    }

    private int[] count(ServerLevel world) {
        int gates=0, dust=0, lamps=0, missing=0;
        for (var pos : origins) {
            var gate = world.getBlockState(pos.south());
            var wire = world.getBlockState(pos.south(2));
            var lamp = world.getBlockState(pos.south(3));
            if ((!gate.is(Blocks.REPEATER)&&!gate.is(Blocks.OBSERVER))||!wire.is(Blocks.REDSTONE_WIRE)||!lamp.is(Blocks.REDSTONE_LAMP)) {
                missing++; continue;
            }
            if (gate.getValue(BlockStateProperties.POWERED)) gates++;
            if (wire.getValue(RedStoneWireBlock.POWER)==15) dust++;
            else if(wire.getValue(RedStoneWireBlock.POWER)!=0) missing++;
            if (lamp.getValue(RedstoneLampBlock.LIT)) lamps++;
        }
        return new int[]{gates,dust,lamps,missing};
    }

    private void frame(TickEvent.ServerTickEvent e) {
        if (e.phase!=TickEvent.Phase.END || pattern.equals("none")) return;
        long t = e.getServer().overworld().getGameTime()-start;
        if (t<1 || t>10) return;
        boolean gate = pattern.equals("off") ? t<2 : t>=2 && (!pattern.equals("pulse") || t<4);
        boolean lit = pattern.equals("off") ? t<6 : t>=2 && (!pattern.equals("pulse") || t<8);
        for (var world : e.getServer().getAllLevels()) {
            int[] values = count(world);
            int signal = gate ? origins.size() : 0;
            if (values[0]!=signal || values[1]!=signal || values[2]!=(lit ? origins.size() : 0) || values[3]!=0) {
                if (wrong++==0) first = world.dimension().location()+"@"+t+Arrays.toString(values);
            }
            frames++;
        }
    }

    private int report(MinecraftServer server) {
        int[] sums = new int[4];
        for (var level : server.getAllLevels()) {
            int[] values = count(level);
            for (int i=0;i<4;i++) sums[i]+=values[i];
        }
        System.out.println("RF_CIRCUIT_RESULT mode="+pattern+" frames="+frames+" wrong="+wrong+" gates="+sums[0]
                +" dust="+sums[1]+" lamps="+sums[2]+" missing="+sums[3]+" changes="+changes+" bad="+bad
                +" readers="+reads+" overlap="+peak+" threads="+new TreeSet<>(readers)+" first="+first);
        return 1;
    }
}

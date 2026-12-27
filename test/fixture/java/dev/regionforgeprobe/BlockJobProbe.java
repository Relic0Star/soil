package dev.regionforgeprobe;

import com.mojang.brigadier.arguments.*;
import dev.regionforge.api.*;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.UnaryOperator;

/** Test-only controls for blocked, replaced, unloaded and cancelled machines. */
final class BlockJobProbe {
    private final Map<String,RegionTask> jobs = new HashMap<>();
    private final Set<String> delivered = new HashSet<>();
    private static final CountDownLatch release = new CountDownLatch(1);
    private BlockEntity remembered;

    BlockJobProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfblock").requires(s -> s.hasPermission(4))
            .then(Commands.literal("add").then(Commands.argument("pos",BlockPosArgument.blockPos())
                .then(Commands.argument("id",StringArgumentType.word())
                .then(Commands.argument("steps",IntegerArgumentType.integer(1,72000))
                .executes(c->add(c.getSource().getLevel().getBlockEntity(BlockPosArgument.getLoadedBlockPos(c,"pos")),
                        StringArgumentType.getString(c,"id"),IntegerArgumentType.getInteger(c,"steps")))))))
            .then(Commands.literal("cancel").then(Commands.argument("id",StringArgumentType.word()).executes(c->{
                var job=jobs.get(StringArgumentType.getString(c,"id"));
                return job!=null && job.cancel()?1:0;
            })))
            .then(Commands.literal("cancelcheck").then(Commands.argument("pos",BlockPosArgument.blockPos())
                .executes(c->cancelCheck(c.getSource().getLevel().getBlockEntity(BlockPosArgument.getLoadedBlockPos(c,"pos"))))))
            .then(Commands.literal("modecheck").then(Commands.argument("pos",BlockPosArgument.blockPos())
                 .then(Commands.argument("label",StringArgumentType.word())
                 .executes(c->modeCheck(c.getSource().getLevel().getBlockEntity(BlockPosArgument.getLoadedBlockPos(c,"pos")),
                         StringArgumentType.getString(c,"label"))))))
            .then(Commands.literal("retired").executes(c->add(remembered,"retired",3)))
            .then(Commands.literal("release").executes(c->{release.countDown();return 1;})));
    }

    // Test fixture only. Deliberately hold the owner for four clock pulses.
    // The control, in the very same cell, must finish before the owner polls.
    private int cancelCheck(BlockEntity target) {
        var owner = Thread.currentThread();
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var advanced = new CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var writes = new java.util.concurrent.atomic.AtomicInteger();
        RegionTask cancelled = RegionScheduler.simulateBlockEntity(target, 12, 0, n -> {
            if (Thread.currentThread() == owner) throw new AssertionError("owner ran a simulation step");
            calls.incrementAndGet();
            started.countDown();
            hold(resume);
            return n + 1;
        }, (b,n) -> writes.incrementAndGet());
        RegionTask control = RegionScheduler.simulateBlockEntity(target, 4, 0, n -> {
            if (Thread.currentThread() == owner) throw new AssertionError("owner ran a control step");
            if (n == 3) advanced.countDown();
            return n + 1;
        }, (b,n) -> {
            if (b != target || n != 4 || Thread.currentThread() != owner) throw new AssertionError("bad control");
            writes.incrementAndGet();
        });
        try {
            hold(started);
            if (!cancelled.cancel() || cancelled.cancel()) throw new AssertionError("cancel claim");
        } finally { resume.countDown(); }
        hold(advanced);
        System.out.println("RF_CANCEL_PAUSED_calls=" + calls.get() + "_writes=" + writes.get());
        cancelled.result().thenCombine(control.result(), (a,b) -> {
            System.out.println("RF_CANCEL_DONE_" + a + "_" + b + "_calls=" + calls.get()
                    + "_writes=" + writes.get() + "_owner=" + (Thread.currentThread() == owner));
            return 0;
        });
        return 1;
    }

    private static void hold(CountDownLatch latch) {
        try {
            if (!latch.await(4, TimeUnit.SECONDS)) throw new AssertionError("cancel probe stalled");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    // Completing a task can synchronously run another mod's callback on the
    // owner. Try to undo an administrator's stop during both cleanup stages.
    private int modeCheck(BlockEntity target,String label) {
        var level=(net.minecraft.server.level.ServerLevel)Objects.requireNonNull(target.getLevel());
        var pos=target.getBlockPos();
        var server=level.getServer();
        var owner=Thread.currentThread();
        var source=server.createCommandSourceStack().withSuppressedOutput();
        int ticks=label.equals("resumed")?3:72000;
        RegionTask clock=RegionScheduler.simulate(server,level.dimension(),pos.getX()>>4,pos.getZ()>>4,ticks,
                l->0,n->n+1,(l,n)->{
                    if (n!=ticks || Thread.currentThread()!=owner) throw new IllegalStateException("clock result");
                    System.out.println("RF_MODE_COMMIT_"+label+"_clock");
                });
        RegionTask block=RegionScheduler.afterBlockEntity(target,ticks,b->{
            if (b!=target || Thread.currentThread()!=owner) throw new IllegalStateException("block result");
            System.out.println("RF_MODE_COMMIT_"+label+"_block");
        });
        for(var entry:Map.of("clock",clock,"block",block).entrySet()){
            entry.getValue().result().whenComplete((outcome,error)->{
                String id=label+"_"+entry.getKey();
                System.out.println("RF_MODE_RESULT_"+id+"_"+(error==null?outcome.name():"THREW")
                        +"_owner="+(Thread.currentThread()==owner));
                if(outcome!=RegionTask.Outcome.STOPPED||label.equals("disabled")||Thread.currentThread()!=owner)return;
                int show=server.getCommands().performPrefixedCommand(source,"regionforge status");
                int changed=server.getCommands().performPrefixedCommand(source,"regionforge auto");
                System.out.println("RF_MODE_NESTED_"+id+"_status="+show+"_auto="+changed);
            });
        }
        return 1;
    }

    private record State(int step,long digest) {
        State advance() {
            if (!Thread.currentThread().getName().startsWith("RegionForge-Clock-"))
                throw new IllegalStateException("wrong compute thread");
            return new State(step+1,Long.rotateLeft(digest+step,17)^79L);
        }
    }

    private static State stall(State s) {
        if (s.step()==1) {
            System.out.println("RF_BLOCK_HELD");
            try {
                if (!release.await(25,TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            } catch(InterruptedException e) { throw new IllegalStateException(e); }
        }
        return s.advance();
    }

    private void deliver(BlockEntity original,BlockEntity current,String id,int n,Thread owner) {
        if (owner!=Thread.currentThread() || current!=original || current.isRemoved()
                || current.getLevel().getBlockEntity(current.getBlockPos())!=current)
            throw new IllegalArgumentException("not current on owner");
        if (id.equals("badcommit")) throw new IllegalArgumentException("controlled commit exception");
        if (!delivered.add(id)) throw new IllegalArgumentException("duplicate delivery");
        if (current instanceof BarrelBlockEntity barrel) {
            boolean crate=id.matches("(?:timer)?crate[0-7]r[0-4]");
            int slot=crate?id.charAt(id.length()-1)-'0':switch(id) {
                case "far","rebound","dimension" -> 0;
                case "timerchain","timercheck" -> 1;
                case "nested" -> 2;
                default -> throw new IllegalArgumentException("unexpected barrel delivery");
            };
            if(!barrel.getItem(slot).isEmpty())throw new IllegalArgumentException("occupied");
            int count=n;
            if(crate) {
                int site=id.charAt(id.length()-3)-'0';
                count=1+Math.floorMod(n+site*7+slot*11,63);
                var p=barrel.getBlockPos();
                System.out.println("RF_CRATE_WRITE_"+id+"_"+p.getX()+"_"+p.getY()+"_"+p.getZ()+"_"+slot+"_"+count);
            }
            barrel.setItem(slot,new ItemStack(Items.EMERALD,count));
            barrel.setChanged();
        }
        System.out.println("RF_BLOCK_COMMIT_"+id+"_"+n+"_"+current.getClass().getSimpleName());
    }

    private int add(BlockEntity target,String id,int ticks) {
        Objects.requireNonNull(target);
        if (jobs.containsKey(id)) throw new IllegalStateException("duplicate id");
        if (id.equals("stall")) {
            remembered=target;
            CompletableFuture.runAsync(()->{
                try {
                    RegionScheduler.afterBlockEntity(target,1,b->{throw new IllegalStateException("off-owner");});
                } catch(IllegalStateException expected) { System.out.println("RF_BLOCK_WRONG_THREAD_REJECTED"); }
            });
        }
        var owner=Thread.currentThread();
        RegionTask job;
        if(id.startsWith("timer")) job=RegionScheduler.afterBlockEntity(target,ticks,b->{
            deliver(target,b,id,ticks,owner);
            if(id.equals("timerchain"))add(b,"nested",3);
        });
        else {
            UnaryOperator<State> step=switch(id) {
                case "stall" -> BlockJobProbe::stall;
                case "badstep" -> s->{throw new IllegalArgumentException("controlled compute exception");};
                default -> State::advance;
            };
            job=RegionScheduler.simulateBlockEntity(target,ticks,new State(0,37L),step,(b,s)->{
                long digest=37L;
                for(int i=0;i<ticks;i++)digest=Long.rotateLeft(digest+i,17)^79L;
                if(s.step()!=ticks || digest!=s.digest())throw new IllegalArgumentException("wrong progress");
                deliver(target,b,id,ticks,owner);
            });
        }
        jobs.put(id,job);
        job.result().whenComplete((outcome,error)->{
            jobs.remove(id);
            System.out.println("RF_BLOCK_RESULT_"+id+"_"+(error==null?outcome.name():"THREW")
                    +"_owner="+(Thread.currentThread()==owner));
        });
        return 1;
    }
}

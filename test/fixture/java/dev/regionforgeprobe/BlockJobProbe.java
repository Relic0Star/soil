package dev.regionforgeprobe;

import com.mojang.brigadier.arguments.*;
import com.mojang.serialization.JsonOps;
import dev.regionforge.api.*;
import dev.regionforge.core.PreparedQueue;
import dev.regionforge.mixin.ChunkTicksAccess;
import dev.regionforge.runtime.DimensionTicks;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.level.ChunkEvent;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.UnaryOperator;

/** Test-only controls for blocked, replaced, unloaded and cancelled machines. */
final class BlockJobProbe {
    private final Map<String,RegionTask> jobs = new HashMap<>();
    private final Set<String> delivered = new HashSet<>();
    private static final CountDownLatch release = new CountDownLatch(1);
    private BlockEntity remembered;

    private record QueueIdentity(ChunkTicksAccess<?> container, PriorityQueue<?> heap) {
        static QueueIdentity inspect(Object container) {
            if (!(container instanceof ChunkTicksAccess<?> access) || container.getClass() != LevelChunkTicks.class)
                throw new IllegalStateException("Unexpected tick container");
            var heap = PreparedQueue.stockHeap(access.regionforge$getQueue(), ScheduledTick.DRAIN_ORDER);
            if (heap == null) throw new IllegalStateException("Unexpected tick heap");
            return new QueueIdentity(access, heap);
        }
        boolean unchanged(Object current) {
            return container == current && heap == container.regionforge$getQueue();
        }
        boolean distinct(QueueIdentity other) {
            return container != other.container && heap != other.heap;
        }
    }

    private record Watch(ServerLevel level, LevelChunk chunk, BlockPos pos, Thread owner, QueueIdentity blocks, QueueIdentity fluids) {
        boolean replacedBy(LevelChunk next) {
            var b = QueueIdentity.inspect(next.getBlockTicks());
            var f = QueueIdentity.inspect(next.getFluidTicks());
            return blocks.distinct(fluids) && b.distinct(f) && blocks.distinct(b) && blocks.distinct(f)
                    && fluids.distinct(b) && fluids.distinct(f);
        }
    }
    private volatile Watch watched;
    private boolean unloaded, absent, reticketed;
    private LevelChunk loaded;
    private BlockEntity replacement;
    private final CountDownLatch unblock = new CountDownLatch(1);

    BlockJobProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    // Load can precede FULL. Only record identity here, then inspect the map in observe().
    private void onLoad(ChunkEvent.Load event) {
        var original = watched;
        if (original == null || event.getLevel() != original.level()
                || !event.getChunk().getPos().equals(new ChunkPos(original.pos()))) return;
        if (Thread.currentThread() != original.owner() || !reticketed || loaded != null
                || !(event.getChunk() instanceof LevelChunk next)) {
            System.err.println("RF_EVICT_FAILED early, duplicate or unexpected load");
            return;
        }
        loaded = next;
        System.out.println("RF_EVICT_LOAD");
    }

    // The test retains a reference to compare identities, not to infer garbage collection.
    private void onUnload(ChunkEvent.Unload event) {
        var original = watched;
        if (original == null || event.getChunk() != original.chunk()) return;
        if (Thread.currentThread() != original.owner() || unloaded) {
            System.err.println("RF_EVICT_FAILED duplicate or off-owner unload");
            return;
        }
        if (!original.blocks().unchanged(original.chunk().getBlockTicks())
                || !original.fluids().unchanged(original.chunk().getFluidTicks())) {
            System.err.println("RF_EVICT_FAILED original tick queues changed before unload");
            return;
        }
        unloaded = true;
        System.out.println("RF_EVICT_UNLOAD tick=" + original.chunk().getLevel().getGameTime());
    }

    // Forge posts Unload before the save. Read later through the ordered I/O queue.
    // A detached position and the returned NBT are the only game data used by the continuation.
    private static void readBarrel(ChunkStorage storage, BlockPos pos, String phase) {
        storage.read(new ChunkPos(pos)).thenApply(nbt -> storedItems(nbt.orElseThrow(), pos))
                .whenComplete((items, error) -> System.out.println("RF_EVICT_READ_" + phase
                        + (error == null ? items : " RF_EVICT_FAILED " + error) + " RF_READ_DONE"));
    }

    private static String storedItems(CompoundTag chunk, BlockPos pos) {
        var blocks = chunk.getList("block_entities", Tag.TAG_COMPOUND);
        if (chunk.getInt("xPos") != (pos.getX() >> 4) || chunk.getInt("zPos") != (pos.getZ() >> 4)
                || !chunk.contains("LastUpdate", Tag.TAG_LONG) || blocks.size() != 1)
            throw new IllegalStateException("Unexpected saved chunk at " + pos);
        var barrel = blocks.getCompound(0);
        if (!barrel.getString("id").equals("minecraft:barrel") || barrel.getInt("x") != pos.getX()
                || barrel.getInt("y") != pos.getY() || barrel.getInt("z") != pos.getZ()
                || !barrel.contains("Items", Tag.TAG_LIST))
            throw new IllegalStateException("Missing saved barrel at " + pos);
        return " last=" + chunk.getLong("LastUpdate") + " items=" + NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, barrel.get("Items"));
    }

    // This observer must never load a chunk or instantiate a block entity from pending NBT.
    private int observe(MinecraftServer server) {
        if (Thread.currentThread() != server.getRunningThread() || !server.isDedicatedServer()) return 0;
        var root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        if (root == null || !root.toString().matches("rf-evictclock-[a-z0-9-]{1,30}")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"),LinkOption.NOFOLLOW_LINKS)
                || !(remembered instanceof BarrelBlockEntity)) return 0;
        var level = server.overworld();
        if (unloaded && watched == null) return 0;
        var pos = watched == null ? remembered.getBlockPos().immutable() : watched.pos();
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4,pos.getZ() >> 4);
        String phase;
        boolean read;
        if (watched == null) {
            if (chunk == null || remembered.getLevel() != level
                    || chunk.getBlockEntities().get(pos) != remembered) return 0;
            watched = new Watch(level, chunk, pos, Thread.currentThread(), QueueIdentity.inspect(chunk.getBlockTicks()),
                    QueueIdentity.inspect(chunk.getFluidTicks()));
            MinecraftForge.EVENT_BUS.addListener(this::onUnload);
            MinecraftForge.EVENT_BUS.addListener(this::onLoad);
            phase = "ARMED";
            read = true;
        } else if (!unloaded) return 0;
        else if (chunk == null) {
            read = !absent;
            absent = true;
            phase = "ABSENT";
        } else {
            var current = chunk.getBlockEntities().get(pos);
            if (!absent || chunk != loaded || chunk == watched.chunk() || !(current instanceof BarrelBlockEntity)
                    || current == remembered || current.isRemoved() || current.getLevel() != level
                    || !pos.equals(current.getBlockPos()) || !watched.replacedBy(chunk)) return 0;
            replacement = current;
            watched = null;
            phase = "REPLACED";
            read = false;
        }
        System.out.println("RF_EVICT_" + phase + " tick=" + level.getGameTime());
        if (read) readBarrel(level.getChunkSource().chunkMap, pos, phase);
        return 1;
    }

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
            .then(Commands.literal("lifecycle").then(Commands.argument("pos",BlockPosArgument.blockPos())
                .then(Commands.argument("unload",BoolArgumentType.bool())
                .executes(c->lifecycle(c.getSource().getLevel().getBlockEntity(BlockPosArgument.getLoadedBlockPos(c,"pos")),
                        BoolArgumentType.getBool(c,"unload"))))))
            .then(Commands.literal("modewave").then(Commands.argument("disable",BoolArgumentType.bool())
                .executes(c->modeWave(c.getSource().getServer(),BoolArgumentType.getBool(c,"disable")))))
            .then(Commands.literal("modebatch").executes(c->modeBatch(c.getSource().getServer())))
            .then(Commands.literal("modecheck").then(Commands.argument("pos",BlockPosArgument.blockPos())
                 .then(Commands.argument("label",StringArgumentType.word())
                 .executes(c->modeCheck(c.getSource().getLevel().getBlockEntity(BlockPosArgument.getLoadedBlockPos(c,"pos")),
                         StringArgumentType.getString(c,"label"))))))
            .then(Commands.literal("observe").executes(c -> observe(c.getSource().getServer())))
            .then(Commands.literal("reticket").executes(c -> {
                if (!absent || watched == null || reticketed || Thread.currentThread() != watched.owner()) return 0;
                reticketed = true;
                System.out.println("RF_EVICT_RETICKET");
                return 1;
            }))
            .then(Commands.literal("unblock").executes(c -> {
                System.out.println("RF_EVICT_RELEASE");
                unblock.countDown();
                return 1;
            }))
            .then(Commands.literal("retired").executes(c->add(remembered,"retired",3)))
            .then(Commands.literal("release").executes(c->{release.countDown();return 1;})));
    }

    // Both registrations and the entire lifetime change precede the next owner poll.
    private int lifecycle(BlockEntity target, boolean unload) {
        if (!(target instanceof BarrelBlockEntity barrel) || !barrel.isEmpty()) throw new IllegalArgumentException("empty barrel required");
        var level = Objects.requireNonNull(target.getLevel());
        var pos = target.getBlockPos();
        String kind = unload ? "unload" : "rebind";
        add(target,"timerold"+kind,2);
        if (unload) target.onChunkUnloaded();
        else level.removeBlockEntity(pos);
        boolean removed = target.isRemoved();
        target.reviveCaps();
        if (!unload) level.setBlockEntity(target);
        if (removed == unload || target.isRemoved() || level.getBlockEntity(pos) != target)
            throw new IllegalStateException("barrel lifetime transition failed");
        return add(target,"timerfresh"+kind,3);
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

    // A completion may post a nested tick. A later capture may turn off parallel work.
    private int modeWave(MinecraftServer server, boolean disable) {
        if (!server.isDedicatedServer() || Thread.currentThread()!=server.getRunningThread()) return 0;
        var engine=Objects.requireNonNull(dev.regionforge.RegionForge.engine());
        var dimension=server.overworld().dimension();
        var source=server.createCommandSourceStack().withSuppressedOutput();
        long owner=Thread.currentThread().getId();
        RegionScheduler.submitIndependent(server,dimension,-24,-24,l->1,n->n,(level,n)->{
            var wave=new ArrayList<RegionTask>();
            for(int x : new int[]{-24,24}){
                wave.add(RegionScheduler.submit(server,dimension,x,-24,l->{
                    if (Thread.currentThread().getId()!=owner) throw new IllegalStateException("capture owner");
                    if (x<0 && disable && server.getCommands().performPrefixedCommand(source,"regionforge off")!=1)
                        throw new IllegalStateException("capture switch");
                    return x;
                },value->Thread.currentThread().getId()==owner,(world,local)->
                    System.out.println("RF_MAIL_COMMIT x="+x+" local="+local+" owner="+(Thread.currentThread().getId()==owner))));
            }
            engine.beforeTick(server);
            long completed=wave.stream().filter(t->t.result().toCompletableFuture().isDone()).count();
            System.out.println("RF_MAIL_RETURN completed="+completed+" owner="+(Thread.currentThread().getId()==owner));
        });
        return 1;
    }

    // Arm only in the dedicated dimension-batch fixture. Check both sides of the worker barrier.
    private boolean armed;
    private int modeBatch(MinecraftServer server) {
        if (armed || !server.isDedicatedServer() || Thread.currentThread()!=server.getRunningThread()) return 0;
        armed=true;
        var level=server.overworld();
        var source=server.createCommandSourceStack().withSuppressedOutput();
        class Hooks {
            boolean start, body, end;
            int tick;
            void attempt(String phase,String mode) {
                boolean owner=Thread.currentThread()==server.getRunningThread();
                boolean parallel=DimensionTicks.isParallel(), primary=DimensionTicks.owner()==level;
                int result=owner?server.getCommands().performPrefixedCommand(source,"regionforge "+mode):-1;
                System.out.println("RF_BATCH_"+phase+" owner="+owner+" parallel="+parallel+" primary="+primary+" result="+result);
            }
            void phase(TickEvent.LevelTickEvent e) {
                if (e.level!=level || end) return;
                if (!start && e.phase==TickEvent.Phase.START) {
                    start=true;
                    tick=server.getTickCount();
                    attempt("PRE","safe");
                } else if (start && e.phase==TickEvent.Phase.END) {
                    end=true;
                    attempt(body && tick==server.getTickCount()?"POST":"INCOMPLETE","auto");
                }
            }
            void living(LivingEvent.LivingTickEvent e) {
                if (e.getEntity().level()!=level || !start || body || end || !e.getEntity().getTags().contains("rf_mode_batch")) return;
                body=true;
                attempt("BODY","off");
            }
        }
        var hooks=new Hooks();
        MinecraftForge.EVENT_BUS.addListener(hooks::phase);
        MinecraftForge.EVENT_BUS.addListener(hooks::living);
        return 1;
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

    private static State late(State state, CountDownLatch gate) {
        System.out.println("RF_EVICT_HELD");
        try {
            if (!gate.await(25,TimeUnit.SECONDS)) throw new IllegalStateException("late step timeout");
        } catch (InterruptedException | IllegalStateException ex) {
            // A retired resident discards failures as well as results.
            System.err.println("RF_EVICT_FAILED late step did not resume");
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
        var next = state.advance();
        System.out.println("RF_EVICT_RETURNED");
        return next;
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
                case "far","rebound","evictnear","dimension","timerfreshrebind","timerfreshunload" -> 0;
                case "timerchain","timercheck","timeroldrebind","timeroldunload" -> 1;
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
            var gate = unblock;
            if (id.equals("late") && (watched == null || target != remembered || ticks != 1))
                throw new IllegalArgumentException("late step requires the original watched barrel");
            if (id.equals("rebound") && replacement != null && target != replacement)
                throw new IllegalArgumentException("replacement changed before submission");
            UnaryOperator<State> step=switch(id) {
                case "stall" -> BlockJobProbe::stall;
                case "late" -> s -> late(s,gate);
                case "rebound","evictnear" -> replacement == null ? State::advance : s -> {
                    if (s.step() == 0) System.out.println(id.equals("rebound") ? "RF_EVICT_ENTERED" : "RF_EVICT_NEIGHBOUR");
                    return s.advance();
                };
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

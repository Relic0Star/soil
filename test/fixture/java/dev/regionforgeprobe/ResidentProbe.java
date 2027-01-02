package dev.regionforgeprobe;

import com.mojang.brigadier.arguments.*;
import dev.regionforge.api.*;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import java.nio.file.*;
import java.util.*;

/** Real player session callbacks. These commands exist only inside the fixture. */
final class ResidentProbe {
    private final Map<String,RegionTask> open = new HashMap<>();

    ResidentProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfalarm").requires(s -> s.hasPermission(4))
            .then(Commands.literal("add").then(Commands.argument("target", EntityArgument.player())
                .then(Commands.argument("id", StringArgumentType.word())
                .then(Commands.argument("delay", IntegerArgumentType.integer(1,72000))
                .executes(c -> add(EntityArgument.getPlayer(c,"target"), StringArgumentType.getString(c,"id"),
                        IntegerArgumentType.getInteger(c,"delay")))))))
            .then(Commands.literal("cancel").then(Commands.argument("id",StringArgumentType.word()).executes(c -> {
                var t=open.get(StringArgumentType.getString(c,"id"));
                return t!=null && t.cancel()?1:0;
            }))));
    }

    // An immutable, deterministic workload. No level or network references
    // enter the regional step. A stale retry cannot change the final digest.
    private record State(int steps, long value) {
        private State step() {
            if (!Thread.currentThread().getName().startsWith("RegionForge-Clock-"))
                throw new IllegalStateException("simulation ran on the wrong thread");
            return new State(steps + 1, Long.rotateLeft(value ^ steps, 17) + 197L);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void throwDirect(String id) throws T {
        System.out.println("RF_DIRECT_THROW_"+id);
        throw (T) new Throwable("direct mod throwable");
    }

    private int add(ServerPlayer p, String id, int delay) {
        boolean direct = id.equals("direct") || id.equals("simdirect");
        if (direct && (!SessionProbe.fixture(p.serverLevel().getServer()) || !SessionProbe.fixtureClient(p))) return 0;
        if (open.containsKey(id)) throw new IllegalStateException("duplicate alarm");
        var owner=Thread.currentThread();
        java.util.function.Consumer<ServerPlayer> fire=current -> {
            if (current!=p || Thread.currentThread()!=owner) throw new IllegalStateException("wrong recipient or thread");
            if (id.equals("gapclose")) {
                var server=current.getServer();
                var world=server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
                if (!server.isDedicatedServer() || world==null || !world.toString().matches("rf-residents-[a-z0-9-]+")
                        || !Files.isRegularFile(Path.of(".regionforge-test-only"),LinkOption.NOFOLLOW_LINKS)
                        || !current.getGameProfile().getName().equals("RFSlow") || !current.connection.isAcceptingMessages())
                    throw new AssertionError("Expected the connected residents fixture player");
                current.connection.connection.disconnect(net.minecraft.network.chat.Component.literal("fixture complete"));
                return;
            }
            if (id.equals("simlink")) throw new NoClassDefFoundError("fixture");
            if (id.equals("alarmcheck")) throw new AssertionError("timer assertion");
            if (direct) throwDirect(id);
            if (id.startsWith("fail")) throw new IllegalStateException("deliberate fixture failure");
            String value = "RF_ALARM_"+id+"_"+current.level().dimension().location()+"_"
                    +current.chunkPosition().x+"_"+current.chunkPosition().z;
            current.sendSystemMessage(net.minecraft.network.chat.Component.literal(value));
            System.out.println(value);
            if (id.startsWith("chain")) add(current,"nested",3);
        };
        RegionTask task;
        if (id.startsWith("sim")) {
            java.util.function.UnaryOperator<State> update=id.startsWith("simerror")
                    ? state -> { throw new IllegalStateException("controlled worker exception"); }
                    : State::step;
            task=RegionScheduler.simulatePlayer(p,delay,new State(0,41L),update,(current,state)->{
                long expected=41L;
                for(int i=0;i<delay;i++) expected=Long.rotateLeft(expected ^ i,17)+197L;
                if (state.steps()!=delay || state.value()!=expected)
                    throw new IllegalStateException("wrong number or order of published steps");
                fire.accept(current);
                System.out.println("RF_SIM_COMMIT_"+id+"_"+state.steps());
            });
        } else task=RegionScheduler.afterPlayer(p,delay,fire);
        open.put(id,task);
        task.result().whenComplete((result,error)->{
            open.remove(id);
            if (id.equals("gapwrite")) {
                boolean pending=Thread.currentThread()==owner && !p.connection.isAcceptingMessages()
                        && !p.hasDisconnected() && p.isAlive() && !p.isRemoved()
                        && p.getServer().getPlayerList().getPlayer(p.getUUID())==p;
                System.out.println("RF_GAP_BEFORE_CLEANUP="+pending);
            }
            System.out.println("RF_ALARM_RESULT_"+id+"_"+(error==null?result.name():"THREW")
                    +"_owner="+(Thread.currentThread()==owner));
        });
        return 1;
    }
}

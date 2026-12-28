package dev.regionforgeprobe;

import com.mojang.brigadier.arguments.*;
import dev.regionforge.api.*;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;

/** Control the lifetime of real entities and force one obsolete worker return. */
final class EntityJobProbe {
    private final Map<String,RegionTask> jobs = new HashMap<>();
    private static final CountDownLatch release = new CountDownLatch(1);
    private static final AtomicBoolean waiting = new AtomicBoolean();
    private static final AtomicBoolean entered = new AtomicBoolean();

    EntityJobProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfentity").requires(s -> s.hasPermission(4))
            .then(Commands.literal("add").then(Commands.argument("target",EntityArgument.entity())
                .then(Commands.argument("id",StringArgumentType.word())
                .then(Commands.argument("steps",IntegerArgumentType.integer(1,72000))
                .executes(c->add(EntityArgument.getEntity(c,"target"),StringArgumentType.getString(c,"id"),
                        IntegerArgumentType.getInteger(c,"steps")))))))
            .then(Commands.literal("cancel").then(Commands.argument("id",StringArgumentType.word()).executes(c->{
                var job=jobs.get(StringArgumentType.getString(c,"id"));
                return job!=null && job.cancel()?1:0;
            })))
            .then(Commands.literal("replace").then(Commands.argument("target",EntityArgument.entity()).executes(c->
                    replace(EntityArgument.getEntity(c,"target")))))
            .then(Commands.literal("capacity").then(Commands.argument("target",EntityArgument.entity()).executes(c->
                    capacity(EntityArgument.getEntity(c,"target")))))
            .then(Commands.literal("release").executes(c->{release.countDown();return 1;})));
    }

    private record State(int n,long digest) {
        State advance() {
            if (!Thread.currentThread().getName().startsWith("RegionForge-Clock-"))
                throw new IllegalStateException("wrong compute thread");
            return new State(n+1,Long.rotateLeft(digest+n,19)^43L);
        }
    }

    // Only the test fixture can block. Deliberately do so across a migration.
    private static State stall(State s) {
        if (!entered.compareAndSet(false,true)) throw new IllegalArgumentException("simultaneous entry");
        try {
            if (s.n()==2 && waiting.compareAndSet(false,true)) {
                System.out.println("RF_ENTITY_HELD");
                if (!release.await(25,TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            }
            return s.advance();
        } catch(InterruptedException e) { throw new IllegalStateException(e); }
        finally { entered.set(false); }
    }
    private static void deliver(Entity original,Entity current,String id,int n,Thread owner) {
        if (current!=original || owner!=Thread.currentThread() || current.isRemoved())
            throw new IllegalArgumentException("non-owner or stale object");
        if (id.equals("badclass")) throw new NoClassDefFoundError("fixture");
        if (id.equals("badcommit")) throw new IllegalArgumentException("controlled commit exception");
        if (!current.addTag("ok_"+id)) throw new IllegalArgumentException("duplicate result");
        System.out.println("RF_ENTITY_COMMIT_"+id+"_"+n+"_"+current.chunkPosition().x+"_"+current.chunkPosition().z);
    }
    private int add(Entity target,String id,int ticks) {
        if (jobs.containsKey(id)) throw new IllegalStateException("duplicate id");
        var owner=Thread.currentThread();
        RegionTask job;
        if (id.startsWith("timer")) job=RegionScheduler.afterEntity(target,ticks,e->{
            deliver(target,e,id,ticks,owner);
            if (id.equals("timerchain")) add(e,"nested",3);
        });
        else {
            UnaryOperator<State> step=switch(id) {
                case "stall" -> EntityJobProbe::stall;
                case "badstep" -> s->{throw new IllegalArgumentException("controlled compute exception");};
                default -> State::advance;
            };
            job=RegionScheduler.simulateEntity(target,ticks,new State(0,81L),step,(e,s)->{
                long digest=81L;
                for (int i=0;i<ticks;i++) digest=Long.rotateLeft(digest+i,19)^43L;
                if(s.n()!=ticks || digest!=s.digest())throw new IllegalStateException("incorrect steps");
                deliver(target,e,id,ticks,owner);
            });
        }
        jobs.put(id,job);
        job.result().whenComplete((outcome,error)->{
            jobs.remove(id);
            System.out.println("RF_ENTITY_RESULT_"+id+"_"+(error==null?outcome.name():"THREW")
                +"_owner="+(Thread.currentThread()==owner));
        });
        return 1;
    }

    private int replace(Entity old) {
        ServerLevel world=(ServerLevel)old.level();
        var id=old.getUUID();
        var copy=new ArmorStand(world,old.getX(),old.getY(),old.getZ());
        copy.setUUID(id);
        copy.setNoGravity(true);
        copy.addTag("replacement");
        old.discard();
        if (!world.addFreshEntity(copy) || world.getEntity(id)!=copy)
            throw new IllegalStateException("same-UUID replacement not registered");
        add(old,"retired",3);
        System.out.println("RF_ENTITY_REPLACED");
        return 1;
    }

    private int capacity(Entity target) {
        var handles=new ArrayList<RegionTask>();
        var owner=Thread.currentThread();
        for (int i=0;i<513;i++)
            handles.add(RegionScheduler.afterEntity(target,72000,e->{throw new IllegalStateException("unexpected commit");}));
        var last=handles.remove(512);
        if (last.result().toCompletableFuture().getNow(null)!=RegionTask.Outcome.OVERLOADED)
            throw new IllegalArgumentException("bad admission limit");
        for (var h:handles) if(!h.cancel()) throw new IllegalArgumentException("could not cancel");
        CompletableFuture.allOf(handles.stream().map(t->t.result().toCompletableFuture()).toArray(CompletableFuture[]::new))
                .thenRun(()->{
                    if (Thread.currentThread()!=owner || handles.stream().anyMatch(h->
                            h.result().toCompletableFuture().getNow(null)!=RegionTask.Outcome.CANCELLED))return;
                    System.out.println("RF_ENTITY_CAPACITY_512_CANCELLED_1_OVERLOADED");
                });
        return 1;
    }
}

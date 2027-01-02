package dev.regionforgeprobe;

import com.mojang.brigadier.arguments.*;
import dev.regionforge.api.*;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import java.nio.file.*;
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
            .then(Commands.literal("uuid").then(Commands.argument("target",EntityArgument.entity()).executes(c->
                    uuid(EntityArgument.getEntity(c,"target")))))
            .then(Commands.literal("rejoin").then(Commands.argument("target",EntityArgument.entity()).executes(c->
                    rejoin(EntityArgument.getEntity(c,"target")))))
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
                System.out.println("RF_ENTITY_RESUMED");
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
        if (id.equals("eggheld") || id.equals("eggfree")) {
            if (!(target instanceof Chicken bird) || !bird.getTags().contains("rf_chicken")
                    || bird.isChickenJockey() || bird.getAge()<=ticks || bird.eggTime<=ticks)
                throw new IllegalArgumentException("Expected an adult countdown control");
            int initial=bird.eggTime, age=bird.getAge();
            // Shadow only. A detached pulse may not correspond to an actual entity visit.
            job=RegionScheduler.simulateEntity(bird,ticks,initial,left->{
                if (!Thread.currentThread().getName().startsWith("RegionForge-Clock-"))
                    throw new IllegalStateException("wrong egg clock thread");
                return left-1;
            },(e,left)->{
                if (Thread.currentThread()!=owner || e!=bird || initial-left!=ticks
                        || initial-bird.eggTime!=age-bird.getAge()) throw new AssertionError("egg clock control");
                System.out.println("RF_EGG_"+id+"_steps="+ticks+" visits="+(initial-bird.eggTime));
            });
        } else if (id.startsWith("timer")) job=RegionScheduler.afterEntity(target,ticks,e->{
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
        return observe(id,job,owner);
    }

    private int observe(String id,RegionTask job,Thread owner) {
        jobs.put(id,job);
        job.result().whenComplete((outcome,error)->{
            jobs.remove(id);
            System.out.println("RF_ENTITY_RESULT_"+id+"_"+(error==null?outcome.name():"THREW")
                +"_owner="+(Thread.currentThread()==owner));
        });
        return 1;
    }

    private int uuid(Entity target) {
        var world=(ServerLevel)target.level();
        var owner=Thread.currentThread();
        var id=target.getUUID();
        var changed=new UUID(0,189);
        var pos=target.chunkPosition();
        if (!(target instanceof ArmorStand stand) || !stand.isMarker() || !target.getTags().contains("rf_uuid")
                || !id.equals(new UUID(0,188)) || world.getEntity(id)!=target || world.getEntity(changed)!=null)
            throw new IllegalArgumentException("expected disposable UUID marker");

        // The mailbox captures the entire wave before committing in submission order.
        observe("uuidold",RegionScheduler.submitEntity(world.getServer(),world.dimension(),id,e->{
            if (e!=target || Thread.currentThread()!=owner || !id.equals(e.getUUID())) throw new AssertionError();
            System.out.println("RF_UUID_CAPTURED");
            return 1;
        },n->n,(e,n)->deliver(target,e,"uuidold",n,owner)),owner);
        var drift=RegionScheduler.submit(world.getServer(),world.dimension(),pos.x,pos.z,level->{
            if (level!=world || Thread.currentThread()!=owner) throw new AssertionError();
            target.setUUID(changed);
            if (!changed.equals(target.getUUID()) || level.getEntity(id)!=target || target.isRemoved()
                    || target.level()!=level || !pos.equals(target.chunkPosition())) throw new AssertionError();
            System.out.println("RF_UUID_SPLIT");
            return 1;
        },n->n,(level,n)->{});
        drift.result().whenComplete((outcome,error)->{
            // Restore even on failure, in this same owner drain before any world save.
            target.setUUID(id);
            if (outcome!=RegionTask.Outcome.COMMITTED || Thread.currentThread()!=owner
                    || !id.equals(target.getUUID()) || world.getEntity(id)!=target) return;
            System.out.println("RF_UUID_RESTORED");
            observe("uuidfresh",RegionScheduler.submitEntity(world.getServer(),world.dimension(),id,
                    Entity::getUUID,value->value,(e,value)->{
                        if (!id.equals(value)) throw new AssertionError();
                        deliver(target,e,"uuidfresh",1,owner);
                    }),owner);
        });
        return observe("uuidcapture",RegionScheduler.submitEntity(world.getServer(),world.dimension(),id,
                e->{throw new AssertionError("captured mismatched UUID");},n->n,
                (e,n)->{throw new AssertionError("committed mismatched UUID");}),owner);
    }

    private int rejoin(Entity target) {
        var world=(ServerLevel)target.level();
        var server=world.getServer();
        var owner=Thread.currentThread();
        var id=target.getUUID();
        var pos=target.chunkPosition();
        var chunk=world.getChunkSource().getChunkNow(pos.x,pos.z);
        if (!server.isDedicatedServer() || owner!=server.getRunningThread()
                || !server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString().startsWith("rf-entities-")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"),LinkOption.NOFOLLOW_LINKS)
                || !(target instanceof ArmorStand stand) || !stand.isMarker() || !target.getTags().contains("rf_cycle")
                || !id.equals(new UUID(0,190)) || world.getEntity(id)!=target || chunk==null)
            throw new IllegalArgumentException("expected disposable rejoin marker");

        // Clock captures precede the ordinary mailbox. That mailbox captures the
        // entire wave before its first commit, so all four old jobs are bound.
        return observe("clockold",RegionScheduler.submitIndependentEntity(server,world.dimension(),id,e->{
            if (e!=target || Thread.currentThread()!=owner) throw new AssertionError();
            System.out.println("RF_CYCLE_CLOCK");
            observe("cycle",RegionScheduler.submit(server,world.dimension(),pos.x,pos.z,l->1,n->n,(level,n)->{
                if (level!=world || Thread.currentThread()!=owner || world.getEntity(id)!=target
                        || !jobs.keySet().containsAll(List.of("timerold","simold","mailold","clockold"))) throw new AssertionError();
                target.discard();
                if (!target.isRemoved() || world.getEntity(id)!=null) throw new AssertionError();
                System.out.println("RF_CYCLE_REMOVED");
                target.revive();
                if (!world.addFreshEntity(target) || world.getEntity(id)!=target || !target.isAlive()
                        || target.level()!=world || !id.equals(target.getUUID()) || !pos.equals(target.chunkPosition())
                        || world.getChunkSource().getChunkNow(pos.x,pos.z)!=chunk) throw new AssertionError();
                System.out.println("RF_CYCLE_REJOINED");
                add(target,"timerfresh",2);
                add(target,"simfresh",2);
                observe("mailfresh",RegionScheduler.submitEntity(server,world.dimension(),id,t->1,v->v,
                        (t,v)->deliver(target,t,"mailfresh",v,owner)),owner);
                observe("clockfresh",RegionScheduler.submitIndependentEntity(server,world.dimension(),id,t->1,v->v,
                        (t,v)->deliver(target,t,"clockfresh",v,owner)),owner);
            }),owner);
            observe("mailold",RegionScheduler.submitEntity(server,world.dimension(),id,t->{
                if (t!=target || Thread.currentThread()!=owner) throw new AssertionError();
                System.out.println("RF_CYCLE_MAIL");
                add(target,"timerold",2);
                add(target,"simold",2);
                return 1;
            },n->n,(t,n)->deliver(target,t,"mailold",n,owner)),owner);
            return 1;
        },n->n,(e,n)->deliver(target,e,"clockold",n,owner)),owner);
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

package dev.regionforgeprobe;

import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.PlayLevelSoundEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.VanillaGameEvent;
import net.minecraftforge.event.entity.living.LivingEvent;

/** Invoke the pinned vanilla step helper inside real living ticks. Listen
 * to both Forge events independently and check order at each position. */
final class StepProbe {
    private volatile Round active;
    private static final class Round {
        final Thread owner=Thread.currentThread();
        final Set<UUID> seen=ConcurrentHashMap.newKeySet();
        final Map<BlockPos,StringBuilder> events=new ConcurrentHashMap<>();
        final AtomicInteger workers=new AtomicInteger(), errors=new AtomicInteger(), done=new AtomicInteger();
        final Method step;
        final boolean cancel;
        Round(boolean cancel) {
            this.cancel=cancel;
            try {
                step=Entity.class.getDeclaredMethod("m_286065_",BlockPos.class,BlockState.class,boolean.class,boolean.class,Vec3.class);
                step.setAccessible(true);
            } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
        void event(Vec3 pos,char tag) {
            var seq=events.get(BlockPos.containing(pos));
            if(seq==null)return;
            if(Thread.currentThread()!=owner)errors.incrementAndGet();
            seq.append(tag);
        }
    }
    StepProbe(){
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::sound);
        MinecraftForge.EVENT_BUS.addListener(this::game);
        MinecraftForge.EVENT_BUS.addListener(this::tick);
    }
    private void commands(RegisterCommandsEvent event){
        var root=Commands.literal("rfsteps").requires(src->src.hasPermission(4));
        for(boolean cancel:new boolean[]{false,true})root.then(Commands.literal(cancel?"cancel":"start").executes(ctx->{
            active=new Round(cancel);
            return 1;
        }));
        root.then(Commands.literal("report").executes(ctx->{
            var r=Objects.requireNonNull(active);
            System.out.println("RF_STEP_RESULT completed="+r.done+" workerSteps="+r.workers+" stepErrors="+r.errors+" positions="+r.events.size());
            return 1;
        }));
        event.getDispatcher().register(root);
    }
    private void sound(PlayLevelSoundEvent.AtPosition e){
        var r=active;
        if(r==null||e.getSound()==null||e.getSound().value()!=SoundEvents.COW_STEP)return;
        r.event(e.getPosition(),'S');
        if(r.cancel)e.setCanceled(true);
    }
    private void game(VanillaGameEvent e){
        var r=active;
        if(r==null||e.getVanillaEvent()!=GameEvent.STEP||e.getCause()==null||!e.getCause().getTags().contains("rf_steps"))return;
        r.event(e.getEventPosition(),'G');
        if(r.cancel)e.setCanceled(true);
    }
    private void tick(LivingEvent.LivingTickEvent e){
        var r=active;
        if(r==null||!(e.getEntity() instanceof Cow cow)||!cow.getTags().contains("rf_steps")
                ||!r.seen.add(cow.getUUID()))return;
        // The stationary NoAI fixtures never resolve ground contact by moving.
        cow.setOnGround(true);
        if(Thread.currentThread()!=r.owner)r.workers.incrementAndGet();
        var pos=cow.blockPosition();
        var trace=new StringBuilder();
        if(r.events.putIfAbsent(pos,trace)!=null)r.errors.incrementAndGet();
        var floor=pos.below();
        var state=cow.level().getBlockState(floor);
        if(!state.is(Blocks.STONE))r.errors.incrementAndGet();
        try {
            for(int i=0;i<16;i++)if(!invoke(r,cow,floor,state,true,true))r.errors.incrementAndGet();
            if(!invoke(r,cow,floor,state,true,false)||!invoke(r,cow,floor,state,false,true)
                    ||!invoke(r,cow,floor,state,false,false)||invoke(r,cow,floor,Blocks.AIR.defaultBlockState(),true,true))r.errors.incrementAndGet();
            if(!trace.toString().equals((cow.isSilent()?"G":"SG").repeat(17)))r.errors.incrementAndGet();
        } catch(ReflectiveOperationException ex){throw new IllegalStateException(ex);}
        r.done.incrementAndGet();
    }
    private boolean invoke(Round round,Cow cow,BlockPos pos,BlockState state,boolean sound,boolean game) throws ReflectiveOperationException {
        return (boolean)round.step.invoke(cow,pos,state,sound,game,Vec3.ZERO);
    }
}

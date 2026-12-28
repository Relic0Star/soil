package dev.regionforgeprobe;

import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.random.WeightedRandomList;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.biome.MobSpawnSettings.SpawnerData;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.level.LevelEvent;

import java.util.List;

/** Observer and mutator for a single command on the test server. */
final class SpawnTableProbe {
    private volatile Thread owner;
    private int operation,visits;
    private SpawnerData extra;
    private BlockPos position;

    SpawnTableProbe(){
        MinecraftForge.EVENT_BUS.addListener(this::register);
        MinecraftForge.EVENT_BUS.addListener(this::observe);
    }
    private void register(RegisterCommandsEvent event){
        event.getDispatcher().register(Commands.literal("rfspawntables").requires(s->s.hasPermission(4))
            .executes(ctx->{check(ctx.getSource().getLevel());return 1;}));
    }
    private void observe(LevelEvent.PotentialSpawns event){
        if(Thread.currentThread()!=owner || event.getPos()!=position)return;
        visits++;
        if(event.getSpawnerDataList().size()!=2)throw new IllegalStateException("bad event input");
        switch(operation){
            case 1 -> event.addSpawnerData(extra);
            case 2 -> event.removeSpawnerData(event.getSpawnerDataList().get(0));
            case 3 -> {
                event.removeSpawnerData(event.getSpawnerDataList().get(1));
                event.addSpawnerData(extra);
            }
            case 4 -> event.setCanceled(true);
        }
    }
    private void check(ServerLevel level){
        var first=new SpawnerData(EntityType.COW,3,1,2);
        var second=new SpawnerData(EntityType.PIG,4,1,3);
        extra=new SpawnerData(EntityType.SHEEP,4,1,3);
        var input=WeightedRandomList.create(List.of(first,second));
        var answers=List.of(List.of(first,second),List.of(first,second,extra),
                List.of(second),List.of(first,extra),List.<SpawnerData>of());
        position=new BlockPos(48,82,129);
        visits=0;
        owner=Thread.currentThread();
        try{
            for(operation=0;operation<answers.size();operation++){
                var result=ForgeEventFactory.getPotentialSpawns(level,MobCategory.CREATURE,position,input);
                if(!result.unwrap().equals(answers.get(operation)) || visits!=operation+1
                        || !input.unwrap().equals(List.of(first,second)) || result==input)
                    throw new IllegalStateException("lost or replayed potential spawn event "+operation);
            }
            System.out.println("RF_SPAWN_TABLES_OK visits="+visits);
        }finally{
            owner=null;
            position=null;
            extra=null;
        }
    }
}

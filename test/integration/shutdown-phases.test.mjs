import assert from 'node:assert/strict';
import {test} from 'node:test';
import {shutdownPhases} from './shutdown-phases.mjs';

const line=(time,message)=>`[${time}] [Server thread/INFO] [minecraft/MinecraftServer]: ${message}\n`;
const chunks=(time,id)=>line(time,"Saving chunks for level 'ServerLevel[rf-blockjobs-s223dcross]'/"+id);
const stop='>>> stop\n',start=line('21:47:08','Stopping server');
const world=chunks('21:47:09','minecraft:overworld'),end=chunks('21:50:22','minecraft:the_end');
const nether=chunks('21:50:22','minecraft:the_nether');
const saved=line('21:50:22','ThreadedAnvilChunkStorage: All dimensions are saved');
const flush='>>> save-all flush\n',say='>>> say RF_END_52_DONE\n';
const game=line('21:47:07','Saved the game'),reply=line('21:47:07','[Not Secure] [Server] RF_END_52_DONE');
const batch=flush+say+game+reply,log=batch+stop+start+world+end+nether+saved;

test('requires the final flush and matching server reply before stop',()=>{
    const prior=batch.replaceAll('_52_','_51_');
    assert.equal(shutdownPhases(prior+log).stopToSavedSeconds,194);
    for(const marker of [flush,say,game,reply]){
        assert.throws(()=>shutdownPhases(prior+log.replace(marker,'')),marker);
        assert.throws(()=>shutdownPhases(log.replace(marker,marker+marker)),marker);
    }
    for(const bad of [log.replace(batch,''),log.replace(say,'>>> list\n'+say),log.replace(stop,'>>> list\n'+stop),
        log.replace(reply,reply.replace('_52_','_51_')),log.replace(game+reply,reply+game),
        log.replace(reply+stop,stop+reply),log.replace(game+reply+stop,stop+game+reply),
        log.replace(game,'Saved the game\n'),log.replace(game,game.replace('Saved','[Server] Saved')),
        log.replace(reply,reply.replace('[Server]','<Player>')),log.replace(reply,reply.replace('Server thread','IO-Worker'))])
        assert.throws(()=>shutdownPhases(bad));
});

test('accepts exactly one final reply before stop with or without the security prefix',()=>{
    for(const ack of [reply,reply.replace('[Not Secure] ','')]){
        assert.equal(shutdownPhases(log.replace(reply,ack)).stopToSavedSeconds,194);
        assert.throws(()=>shutdownPhases(log.replace(stop,ack+stop)));
        assert.throws(()=>shutdownPhases(log.replace(stop,stop+ack)));
    }
});

test('rejects a repeated Saved the game after stop',()=>{
    assert.throws(()=>shutdownPhases(log.replace(stop,stop+game)));
});

test('allows flush save markers but rejects shutdown before the stop command',()=>{
    const saving=chunks('21:47:07','minecraft:overworld')+saved.replace('21:50:22','21:47:07');
    assert.equal(shutdownPhases(log.replace(game,saving+game)).stopToSavedSeconds,194);
    assert.throws(()=>shutdownPhases(log.replace(stop,start+stop)),/Shutdown before stop command/);
});

test('reports whole-second marker gaps even for a slow shutdown, without a verdict',()=>{
    const prior=saved+line('21:47:07','Saved the game');
    const workers='[21:47:08] [Server thread/INFO] [de.re.RegionForge/]: [RegionForge] All worker threads stopped\n';
    const text=prior+log.replace(stop,stop+workers).replace(world,world+line('21:49:00','Saving players'));
    assert.deepEqual(shutdownPhases(text.replaceAll('\n','\r\n')),{
        stopToSavedSeconds:194,phases:[
            {dimension:'minecraft:overworld',secondsToNextMarker:193},
            {dimension:'minecraft:the_end',secondsToNextMarker:0},
            {dimension:'minecraft:the_nether',secondsToNextMarker:0}
        ]
    });
});

test('preserves logged dimension order, including modded dimensions and the last gap',()=>{
    const extra=chunks('21:49:21','example_mod:outer/moon-1');
    const text=batch+stop+start+world+extra+nether+end+saved.replace('21:50:22','21:50:24');
    assert.deepEqual(shutdownPhases(text).phases,[
        {dimension:'minecraft:overworld',secondsToNextMarker:132},
        {dimension:'example_mod:outer/moon-1',secondsToNextMarker:61},
        {dimension:'minecraft:the_nether',secondsToNextMarker:0},
        {dimension:'minecraft:the_end',secondsToNextMarker:2}
    ]);
});

test('rejects missing, repeated, stale, mixed-world and incomplete markers',()=>{
    for(const marker of [stop,start,world,end,nether,saved]){
        assert.throws(()=>shutdownPhases(log.replace(marker,'')),marker);
        assert.throws(()=>shutdownPhases(log.replace(marker,marker+marker)),marker);
    }
    for(const bad of [saved+log.replace(saved,''),world+log.replace(world,''),start+log.replace(start,''),
        batch+stop+world+start+end+nether+saved,batch+stop+start+world+end+saved+nether,log+end,
        log.replace('s223dcross','other'),log.slice(0,-1),log.slice(0,-10),log+'[21:50:23] [Server'])
        assert.throws(()=>shutdownPhases(bad));
});

test('requires exact transcript lines and valid, nondecreasing server timestamps',()=>{
    assert.throws(()=>shutdownPhases(log.replace(world,world+chunks('24:00:00','mod:moon'))),/Invalid server timestamp/);
    for(const marker of [stop,start,world,saved]){
        for(const fake of ['[Server] '+marker,'chat\r'+marker,'chat\u2028'+marker,marker.trimEnd()+' extra\n'])
            assert.throws(()=>shutdownPhases(log.replace(marker,fake)),fake);
    }
    for(const marker of [start,world,saved]){
        for(const fake of [marker.replace('Server thread','IO-Worker'),marker.replace('INFO','WARN'),
            marker.replace('minecraft/MinecraftServer','other/Server'),marker.replace(']: ',']: [Server] ')])
            assert.throws(()=>shutdownPhases(log.replace(marker,fake)),fake);
    }
    for(const time of ['21:47:07','00:00:00','24:00:00','21:60:00','21:47:60','1:47:09'])
        assert.throws(()=>shutdownPhases(log.replace('21:47:09',time)),time);
});

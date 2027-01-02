// node test/integration/adjacent-queues.mjs <disposable v2-main install> <fresh profile>
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {openTestSave} from './anvil.mjs';
import {queueLab} from './queue-lab.mjs';
import {savedBlock} from './saved-block.mjs';

// One 64x64 fill schedules all 16 adjacent queues together. The stone floor
// prevents falling entities and a second wave of ticks on landing.
const chunks=Array.from({length:16},(_,i)=>[32+i%4,32+Math.floor(i/4)]);
const ready=chunks.map(([x,z],i)=>'execute if loaded '+x*16+' 71 '+z*16+' run say RF_READY_'+i+'_OK');
const time='time query gametime',tick=s=>Number(s.match(/The time is (\d+)/)?.[1]);
let referenceWater;
function audit(root,world){
    const {read}=openTestSave(root,world);
    const levels=[];
    let savedSand=0,unlitLamps=0;
    for(const [cx,cz] of chunks){
        const chunk=read('','region',cx,cz);
        assert.deepEqual(chunk.block_ticks,[],'Pending block ticks in '+cx+','+cz);
        assert.deepEqual(chunk.fluid_ticks,[],'Pending fluid ticks in '+cx+','+cz);
        for(let x=cx*16;x<cx*16+16;x++)for(let z=cz*16;z<cz*16+16;z++){
            assert.equal(savedBlock(chunk,x,70,z).Name,'minecraft:stone');
            assert.equal(savedBlock(chunk,x,71,z).Name,'minecraft:sand');
            savedSand++;
            if(x>=544&&z>=544){
                const lamp=savedBlock(chunk,x,80,z);
                assert.equal(lamp.Name,'minecraft:redstone_lamp');
                assert.equal(lamp.Properties.lit,'false');
                unlitLamps++;
            }
            if(x>=513&&x<=542&&z>=513&&z<=542)for(let y=80;y<=82;y++){
                const water=savedBlock(chunk,x,y,z);
                assert.equal(water.Name,'minecraft:water');
                assert.match(water.Properties.level,/^(?:[0-9]|1[0-5])$/);
                if(y===82)assert.equal(water.Properties.level,'0');
                levels.push(Number(water.Properties.level));
            }
        }
    }
    assert.equal(savedSand,4096);
    assert.equal(unlitLamps,1024);
    assert.equal(levels.length,2700);
    referenceWater??=levels;
    assert.deepEqual(levels,referenceWater,'Water levels differ from the first off-mode save');
    return {savedSand,unlitLamps,savedWater:levels.length,
        waterSha256:createHash('sha256').update(Buffer.from(levels)).digest('hex')};
}

await queueLab('adjacent-queues','v2-main',async({root,mode,safe,session,results,status})=>{
    async function exercise({n,batch,until}){
        await batch('regionforge '+mode);
        if(!n)await batch('forceload add 512 512 575 575');
        await until(ready,s=>chunks.every((_,i)=>s.includes('[Server] RF_READY_'+i+'_OK')));
        if(!n)assert.match(await batch('fill 512 70 512 575 70 575 stone'),/Successfully filled 4096 block/);
        const before=status(await batch('regionforge status'));
        if(!n)assert.match(await batch('fill 512 71 512 575 71 575 sand'),/Successfully filled 4096 block/);
        async function sampleAfter(ticks){
            const start=tick(await batch(time));
            assert.ok(Number.isSafeInteger(start));
            await until(time,s=>tick(s)-start>=ticks);
            return status(await batch('regionforge status'));
        }
        const after=await sampleAfter(6);
        const prepared=safe&&!n;
        const inactive={callbackBatches:0,callbackGroups:0,blockCallbacks:0,fluidCallbacks:0,circuitCallbacks:0,
            callbackOwnerCalls:0,worldBatches:0,fallingTicks:0,errors:0};
        const expected={regionBatches:prepared?1:0,groups:prepared?16:0,blockTicks:prepared?4096:0,
            fluidTicks:0,...inactive};
        const diff=(a,b)=>Object.fromEntries(Object.keys(expected).map(k=>[k,b[k]-a[k]]));
        const delta=diff(before,after);
        assert.deepEqual(delta,expected,mode+' restart='+!!n);
        // The process-wide peak only proves overlap if this batch set a new peak.
        if(prepared){
            assert.ok(before.regionPeak<2,'Earlier work obscured queue concurrency');
            assert.ok(after.regionPeak>=2,'No concurrent queue preparation observed');
        }
        // Keep each stimulus separate from the single-batch overlap measurement.
        if(!n){
            assert.match(await batch('fill 512 79 512 543 83 543 glass outline'),/Successfully filled 2420 block/);
            assert.match(await batch('fill 513 82 513 542 82 542 water'),/Successfully filled 900 block/);
        }
        const wet=await sampleAfter(40);
        const water=diff(after,wet);
        if(prepared){
            assert.equal(water.blockTicks,0);
            assert.ok(water.fluidTicks>=900&&water.regionBatches>=1&&water.groups>=4);
            for(const key of Object.keys(inactive))assert.equal(water[key],0,key);
        }else assert.deepEqual(water,expected);
        if(!n){
            assert.match(await batch('fill 544 80 544 575 80 575 redstone_lamp'),/Successfully filled 1024 block/);
            assert.match(await batch('fill 544 79 544 575 79 575 redstone_block'),/Successfully filled 1024 block/);
            assert.match(await batch('execute if block 544 80 544 redstone_lamp[lit=true] run say RF_LIT'),/\[Server\] RF_LIT/);
            assert.match(await batch('fill 544 79 544 575 79 575 stone replace redstone_block'),/Successfully filled 1024 block/);
        }
        const lamps=diff(wet,await sampleAfter(8));
        assert.deepEqual(lamps,prepared?{...expected,blockTicks:1024,groups:4}:expected);
        return {restart:!!n,delta,peakBefore:before.regionPeak,peakAfter:after.regionPeak,water,lamps};
    }
    for(let n=0;n<2;n++){
        await session(exercise);
        Object.assign(results.runs[n],audit(root,results.world));
    }
});

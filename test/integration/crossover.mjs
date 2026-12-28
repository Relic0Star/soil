// Test either entity dispatch or block reads. Keep the other feature off
// throughout the same-process, counterbalanced windows.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
import {dispatchTrial} from './dispatch.mjs';

const [dir,profile,mode,threads,feature]=process.argv.slice(2);
assert.ok(feature===undefined||['--block-pages','--immediate','--dispatch'].includes(feature));
const timing=feature==='--dispatch';
const batched=feature!=='--immediate';
const pages=feature==='--block-pages';
const workers=Number(threads);
assert.ok(mode==='auto'||timing&&['disabled','guard'].includes(mode));
assert.ok([2,4].includes(workers));
const root=fs.realpathSync(dir);
const {session,save,results}=lab(root,profile,mode,pages?'page-cost':'crossover');
assert.deepEqual(results.mods,['regionforge-1.20.1-0.3.9.jar',...(mode==='guard'?['regionforgeprobe.jar']:[])]);
const config=path.join(root,'config','regionforge.properties');
assert.ok(!fs.existsSync(config)||fs.lstatSync(config).isFile());
const original=fs.existsSync(config)?fs.readFileSync(config):null;
const policy=['workers='+workers,'parallel-dimensions=off','independent-tasks=false',
    'scheduled-ticks=false','parallel-chunk-reads=false','machine-ticks=false',
    'parallel-scheduled-callbacks=false','parallel-random-ticks=false','entity-ticks='+!pages,
    'fast-tracking=false','tracking-window=false','entity-data-index=false','goal-player-filter=false',
    'small-section-queries=false','center-first-transfers=false','fast-packet-compression=false','block-page-cache='+pages,'owner-batching='+batched,
    'spawn-player-filter=false','walk-neighbour-filter=false','empty-fluid-finish=false','supporting-block-search=false','chunk-watch-delta=false'];
if(timing)policy.push('adaptive-entity-batches='+(mode!=='disabled'));
const sizes=128, total=4*sizes;
const pens=[[-384,-384],[384,-384],[-384,384],[384,384]];
const p=(x,y,z)=>x+' '+y+' '+z;
const corners=pens.flatMap(([x,z],i)=>[0,31].map(d=>'execute if loaded '+p(x+d,79,z+d)+' run say RF_ROOM_'+i+'_'+d+'_OK'));
const count=['execute store result score animals count if entity @e[tag=rf_live]','scoreboard players get animals count'];
const game=out=>Number(out.match(/The time is (\d+)/)?.[1]);
async function run({n,batch,until,delay}){
    if(timing&&!n)await batch('regionforge safe');
    if(!n)await batch(['scoreboard objectives add count dummy',...pens.map(([x,z])=>'forceload add '+x+' '+z+' '+(x+31)+' '+(z+31))]);
    await until(corners,out=>(out.match(/RF_ROOM_\d_\d+_OK/g)||[]).length===8);
    if(!n){
        const prepare=[],mobs=[];
        for(const [x,z] of pens){
            prepare.push('fill '+p(x,78,z)+' '+p(x+31,84,z+31)+' minecraft:stone hollow',
                'fill '+p(x+1,78,z+1)+' '+p(x+30,78,z+30)+' minecraft:grass_block',
                'fill '+p(x+1,84,z+1)+' '+p(x+30,84,z+30)+' minecraft:air');
            for(let i=0;i<sizes;i++)mobs.push('summon '+['cow','pig','sheep','chicken'][i%4]+' '+
                p(x+2.5+2*(i%14),79,z+2.5+2*Math.floor(i/14))+' {'+(timing?'Age:60000,':'')+'Invulnerable:1b,PersistenceRequired:1b,Tags:["rf_live"]}');
        }
        await batch(prepare);
        assert.equal(((await batch(mobs)).match(/Summoned new /g)||[]).length,total);
    }
    const census=out=>out.includes('animals has '+total+' [count]');
    await until(count,census);
    if(timing) {
        if(n)return {restarted:true,census:census(await batch(count))};
        return dispatchTrial({batch,delay,mode,workers,total,count,census,game});
    }
    const settings=await batch('regionforge status');
    assert.match(settings,/dimensions=off regions=false/);
    assert.ok(settings.includes('entities='+!pages+' '));
    assert.ok(settings.includes('blockPages='+pages+' '));
    for(const key of ['entityDataIndex','goalPlayerFilter','smallSectionQueries','fastPacketCompression','centerFirst','spawnFilter','walkNeighbours','fluidFinish','supportLookup','watchDelta'])
        assert.ok(settings.includes(key+'=false'),key+' active during isolation');
    assert.equal(nums(settings).workers,workers);
    assert.ok(settings.includes('ownerBatching='+batched+' '));
    if(n)return {restarted:true,census:census(await batch(count))};
    async function window(enabled,warmup){
        const beginning=await batch(['regionforge '+(enabled?'auto':'off'),'time query gametime','regionforge status']);
        const a=nums(beginning),start=game(beginning);
        const parallel=enabled&&!pages;
        assert.ok(beginning.includes('entities='+parallel+' '));
        assert.ok(beginning.includes('blockPages='+(enabled&&pages)+' '));
        assert.ok(Number.isFinite(start));
        let tick=start;
        for(let k=0;k<25&&tick-start<112;k++){
            await delay(Math.max(75,(112-(tick-start))*50));
            tick=game(await batch('time query gametime'));
        }
        assert.ok(tick-start>=112);
        const end=await batch(['time query gametime','forge tps','regionforge status',...count]);
        const b=nums(end);
        const elapsed=game(end)-start;
        const ms=Number(end.match(/Overall: Mean tick time: ([\d.]+) ms/)?.[1]);
        const ticks=b.animalTicks-a.animalTicks,groups=b.entityGroups-a.entityGroups;
        assert.ok(census(end)&&ms>0);
        assert.equal(b.worldBatches+b.callbackBatches+b.machineBatches+b.randomBatches+b.clockSteps+b.chunkDecodes,0);
        assert.equal(b.errors+b.clockErrors+b.decodeErrors,0);
        assert.equal(ticks,parallel?elapsed*total:0);
        assert.equal(groups,parallel?elapsed*4:0);
        if(parallel)assert.equal(b.entityPeak,workers);
        if(enabled&&pages)assert.ok(b.blockPageReused>=4 && b.blockPageLive<=512);
        else assert.equal(b.blockPageReused+b.blockPageLive,0);
        const sample={warmup,enabled,elapsed,tick:game(end),ms,ticks,groups,ownerCalls:b.ownerCalls-a.ownerCalls,
            p50:b.p50,p95:b.p95,p99:b.p99,peak:b.entityPeak,census:total};
        Object.assign(sample,{rounds:b.ownerRounds-a.ownerRounds,ownerPeak:b.ownerBatchPeak});
        if(parallel)assert.ok(sample.ownerCalls>=sample.rounds && sample.rounds>0 &&
                sample.ownerPeak>0&&sample.ownerPeak<=workers && sample.rounds*sample.ownerPeak>=sample.ownerCalls);
        else assert.equal(sample.rounds+sample.ownerCalls,0);
        if(pages)Object.assign(sample,{created:b.blockPageCreated-a.blockPageCreated,
            live:b.blockPageLive,reused:b.blockPageReused});
        console.log('sample',JSON.stringify(sample));
        return sample;
    }
    const warmup=[await window(false,true),await window(true,true)];
    const order=workers===2?[0,1,1,0,1,0,0,1]:[1,0,0,1,0,1,1,0];
    const samples=[];
    for(const flag of order)samples.push(await window(Boolean(flag),false));
    return {workers,batched,animals:total,warmup,samples};
}
try {
    results.policy=policy;
    fs.writeFileSync(config,policy.join('\n')+'\n');
    await session(run);
    await session(run);
    assert.equal(results.runs[1].census,true);
    save();
} finally {
    if(original!==null)fs.writeFileSync(config,original);
    else if(fs.existsSync(config)&&fs.readFileSync(config,'utf8')===policy.join('\n')+'\n')fs.unlinkSync(config);
}

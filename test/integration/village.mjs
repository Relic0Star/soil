// Exercise real job-site reservation, profession changes, removal and persistence.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [root,profile,mode='probe']=process.argv.slice(2);
assert.ok(mode==='probe'||mode==='guard');
const parallel=mode==='probe';
const direct=parallel&&!process.argv.includes('--owner-reads');
const {session,save,results}=lab(root,profile,mode,'village');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const cells=[[-384,-384],[384,-384],[-384,384],[384,384]];
const pos=(x,y,z)=>[x,y,z].join(' ');
const ready=cells.map(([x,z],i)=>'execute if loaded '+pos(x,79,z)+' run say RF_PEN_'+i);
const work=type=>cells.map(([x,z])=>'setblock '+pos(x+7,79,z+7)+' '+type);
const query=['rfvillage report','regionforge status'];
const parse=s=>({...nums(s),proof:s.split(/\r?\n/).find(l=>l.includes('RF_VILLAGE_RESULT '))});
const employed=s=>s.includes('people=4 farmers=4 jobs=4 sites=4 invalid=0');
const free=s=>s.includes('people=4 farmers=0 jobs=0 sites=0 invalid=0');
async function exercise({batch,until,n,delay}){
    if(!n)await batch(['time set 1000',...cells.map(([x,z])=>'forceload add '+x+' '+z)]);
    await until(ready,out=>cells.every((_,i)=>out.includes('RF_PEN_'+i)));
    await batch('rfvillage start');
    let idle,first,released,graph;
    if(!n){
        await batch(cells.map(([x,z])=>'fill '+pos(x,78,z)+' '+pos(x+15,84,z+15)+' glass hollow'));
        const spawn=[];
        for(const [index,[x,z]] of cells.entries()){
            spawn.push('summon villager '+pos(x+7.5,79,z+6.5)+
                ' {Tags:["rf_job","rf_retry_'+index+'"],PersistenceRequired:1b,VillagerData:{profession:"minecraft:none",type:"minecraft:plains",level:1}}');
            for(let i=0;i<10;i++)spawn.push('summon cow '+pos(x+2.5+(i%5)*2,79,z+11.5+2*Math.floor(i/5))+
                    ' {PersistenceRequired:1b,Invulnerable:1b}');
        }
        const out=await batch(spawn);
        assert.equal((out.match(/Summoned new /g)??[]).length,44);
        await delay(3200);
        idle=parse(await until(query,free));
        console.log('idle',idle.proof);
        assert.equal(idle.retryUnsafe,0,'retained world random accessed by a regional worker');
        assert.equal(idle.retryOwnerDraws,4+idle.retrySerial);
        assert.equal(idle.retryWorkers,idle.idleWorkers);
        if(parallel){
            assert.ok(idle.villagerTicks>=50&&idle.idleWorkers>=50&&idle.poiOwnerCalls>0);
            assert.match(idle.proof,/RegionForge-Region-/);
        }else assert.equal(idle.idleWorkers+idle.villagerTicks,0);
        if(parallel)assert.ok(idle.poiRetryDraws>=idle.retryWorkers&&idle.retryWorkers>=50);
        else assert.equal(idle.poiRetryDraws+idle.retryWorkers,0);
        await batch('regionforge safe');
        const safe=parse(await until(query,s=>nums(s).retrySerial>=idle.retrySerial+32));
        assert.equal(safe.retryUnsafe,0);
        assert.equal(safe.retryOwnerDraws,4+safe.retrySerial);
        await batch('regionforge auto');
        await batch('forceload add 1608 1608');
        await until('execute if loaded 1608 79 1608 run say RF_GRAPH_LOADED',s=>s.includes('[Server] RF_GRAPH_LOADED'));
        await batch(['setblock 1608 78 1608 minecraft:stone','setblock 1608 79 1608 minecraft:composter',
           'tag @e[type=villager,tag=rf_job,limit=1] add rf_query']);
        await delay(400);
        await batch('rfvillage graph');
        graph=parse(await until(query,s=>s.includes('graphRounds=24 '),15000));
        console.log('graph',graph.proof,'stable',graph.poiSettledReads,'pending',graph.poiPendingReads);
        assert.equal(graph.graphErrors,0);
        if(parallel)assert.ok(graph.graphWorkers>=20);
        else assert.equal(graph.graphWorkers,0);
        if(direct)assert.ok(graph.poiSettledReads>0&&graph.poiPendingReads>0);
        else assert.equal(graph.poiSettledReads+graph.poiPendingReads,0);
        if(parallel&&!process.argv.includes('--uncached'))assert.ok(graph.leaseChunkHits>0&&graph.leaseChunkMisses>0);
        else assert.equal(graph.leaseChunkHits+graph.leaseChunkMisses,0);
        await batch(['setblock 1608 79 1608 air','forceload remove 1608 1608']);
        await batch(['time set 3000',...work('composter')]);
        first=parse(await until(query,employed,45000));
        console.log('claimed',first.proof);
        await delay(1300);
        await batch(work('air'));
        released=parse(await until(query,free,45000));
        console.log('released',released.proof);
        assert.equal(released.wrongOwner,0);
        await batch(work('composter'));
    }
    await until(query,employed,45000);
    await delay(1700);
    const final=parse(await batch(query));
    console.log('final',final.proof);
    assert.ok(employed(final.proof));
    assert.equal(final.wrongOwner+final.retryUnsafe,0);
    assert.ok(final.retrySerial>=32);
    assert.equal(final.retryOwnerDraws,4+final.retrySerial);
    assert.ok(final.farmerTicks>=80);
    assert.equal(final.errors,0);
    return {idle,graph,first,released,final};
}
await session(exercise);
await session(exercise);
save();

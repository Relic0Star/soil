// node test/integration/queue-order.mjs <disposable v2-api install> <fresh profile>
// node test/integration/queue-order.mjs <disposable v2-inventory install> <fresh profile> --industrial
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {openTestSave} from './anvil.mjs';
import {queueLab} from './queue-lab.mjs';
import {savedBlock} from './saved-block.mjs';
import {readFrozen} from './compat-activity.mjs';

const chunks=[32,33].flatMap(x=>[32,33].map(z=>[x,z]));
const expected=new Set();
for(let x=512n;x<=543n;x++)for(let z=512n;z<=543n;z++)expected.add((x<<38n)|(z<<12n)|127n);
let reference,quotaReference;
function probeLine(out,source,marker){
    // Forge can redirect the probe's stdout through its server-thread logger.
    const prefix=/^\[\d{2}:\d{2}:\d{2}\] \[Server thread\/INFO\] \[STDOUT\/\]: \[dev\.regionforgeprobe\.(\w+):[\w$]+:\d+\]: /;
    const rows=out.split(/\r?\n/).map(s=>s.replace(prefix,(full,name)=>name===source?'':full))
        .filter(s=>s.startsWith(marker+' '));
    assert.equal(rows.length,1,'missing or repeated '+marker);
    return rows[0];
}
function quotaOrder(out,safe){
    const line=probeLine(out,'QueueReplacementProbe','RF_QUEUE_QUOTA');
    const match=line.match(/^RF_QUEUE_QUOTA prepared=(true|false) order=(\[[0-9, ]+\])$/);
    assert.ok(match,line);
    assert.equal(match[1],String(safe));
    const positions=JSON.parse(match[2]);
    assert.deepEqual(positions.slice(0,3),[0,1,2]);
    assert.deepEqual(positions.slice(3).sort((a,b)=>a-b),[16,17,18,19]);
    if(!safe)quotaReference=positions;
    else assert.deepEqual(positions,quotaReference,'quota changed the order of tied ticks');
    return positions;
}
function order(out,observed){
    const line=probeLine(out,'PhysicsProbe','RF_PHYSICS_ORDER');
    const row=line.match(/^RF_PHYSICS_ORDER spawned=1024 wrongOwner=0 firstTick=(\d+) lastTick=(\d+) positions=\[(\d+(?:, \d+)*)\]$/);
    assert.ok(row,'Expected 1024 owner-thread falling block joins');
    assert.equal(row[1],row[2],'Joins span more than one game tick');
    const lag=observed-Number(row[1]);
    assert.ok(lag===0||lag===1,'Missed the first scheduled-tick window by '+lag+' ticks');
    const positions=row[3].split(', ').map(BigInt);
    assert.equal(positions.length,1024);
    assert.deepEqual(new Set(positions),expected,'Missing, duplicate or unexpected spawn positions');
    reference??=positions;
    for(const [i,pos] of positions.entries())assert.equal(pos,reference[i],'Spawn order at index '+i);
    return {joinTick:Number(row[1]),observedTick:observed,spawned:positions.length,unique:expected.size,
        wrongOwner:0,orderSha256:createHash('sha256').update(positions.join(',')).digest('hex')};
}
function audit(root,world){
    const {read}=openTestSave(root,world);
    let landed=0;
    for(const [cx,cz] of chunks){
        const chunk=read('','region',cx,cz);
        assert.deepEqual(chunk.block_ticks,[]);
        assert.deepEqual(chunk.fluid_ticks,[]);
        for(let x=16*cx;x<16*cx+16;x++)for(let z=16*cz;z<16*cz+16;z++){
            assert.equal(savedBlock(chunk,x,70,z).Name,'minecraft:stone');
            assert.equal(savedBlock(chunk,x,71,z).Name,'minecraft:sand');
            assert.equal(savedBlock(chunk,x,127,z).Name,'minecraft:air');
            landed++;
        }
    }
    assert.equal(landed,1024);
    return landed;
}

const time='time query gametime',tick=out=>Number(out.match(/The time is (\d+)/)?.[1]);
const ready=chunks.map(([x,z],i)=>'execute if loaded '+x*16+' 127 '+z*16+' run say RF_LOADED_'+i);
const falling='@e[type=minecraft:falling_block]';

const fixture=process.argv[4]==='--industrial'?'v2-inventory':'v2-api';
await queueLab('queue-order',fixture,async({root,mode,safe,session,results,status,inventory})=>{
    function sample(out){
        const s=status(out);
        for(const k of ['worldBatches','workerTicks','entityBatches','fallingTicks','callbackBatches','callbackGroups',
            'blockCallbacks','fluidCallbacks','circuitCallbacks','callbackOwnerCalls','fluidTicks'])assert.equal(s[k],0,k);
        return {regionBatches:s.regionBatches,groups:s.groups,blockTicks:s.blockTicks};
    }
    await session(async({batch,until})=>{
        const review=async()=>inventory.review(batch,await batch(['regionforge status','regionforge compat']));
        if(inventory)results.review=await review();
        else{
            const policy=await batch('regionforge compat report 1');
            const [head,...rows]=policy.split(/\r?\n/).filter(s=>s.includes('{"type":"compat'))
                .map(s=>JSON.parse(s.slice(s.indexOf('{"type":"compat'))));
            assert.deepEqual([head.profile,head.liveGuard,head.entries],['strict','unreviewed-mods',1]);
            const mod=rows.find(r=>r.type==='compat_mod');
            assert.deepEqual([mod.id,mod.legacyTrusted,mod.reviewed,mod.blocked.length],['regionforgeprobe',false,[],8]);
        }
        await batch(['regionforge '+mode,'scoreboard objectives add rf_order dummy','forceload add 512 512 543 543']);
        const detachedQuota=quotaOrder(await batch('rfreplace quota'),safe);
        await until(ready,out=>chunks.every((_,i)=>out.includes('[Server] RF_LOADED_'+i)));
        assert.match(await batch('fill 512 70 512 543 70 543 stone'),/Successfully filled 1024 block/);
        const before=sample(await batch('regionforge status'));
        const diff=s=>Object.fromEntries(Object.keys(before).map(k=>[k,s[k]-before[k]]));
        assert.match(await batch(['rfphysics start','fill 512 127 512 543 127 543 sand']),/Successfully filled 1024 block/);
        // Sample the first observed airborne window before neighbor updates or landings can trigger another batch.
        let flight;
        for(let i=0;i<20;i++){
            flight=await batch(['execute store result score air rf_order if entity '+falling,
                'execute if score air rf_order matches 1024 run say RF_ALL_AIRBORNE','regionforge status',time]);
            if(flight.includes('[Server] RF_ALL_AIRBORNE'))break;
        }
        assert.match(flight,/\[Server\] RF_ALL_AIRBORNE/);
        const first=diff(sample(flight)),start=tick(flight);
        assert.ok(Number.isSafeInteger(start));
        const joins=order(await batch('rfphysics order'),start);
        assert.deepEqual(first,safe?{regionBatches:1,groups:4,blockTicks:1024}:{regionBatches:0,groups:0,blockTicks:0});
        await until(time,out=>tick(out)-start>=90);
        const end=await batch(['execute unless entity '+falling+' run say RF_LANDED','rfphysics order','regionforge status']);
        assert.match(end,/\[Server\] RF_LANDED/);
        assert.deepEqual(order(end,start),joins);
        const total=diff(sample(end));
        for(const k of Object.keys(first))assert.ok(safe?total[k]>=first[k]:total[k]===0,k);
        let ownership=[];
        if(safe){
            const reply=await batch(['save-all flush','regionforge compat activity start','rfreplace ownership',
                'regionforge compat activity stop']);
            assert.match(reply,/Saved the game/);
            assert.equal(probeLine(reply,'QueueOwnershipProbe','RF_QUEUE_OWNERSHIP'),
                'RF_QUEUE_OWNERSHIP kinds=2 sources=3 owner=true chunkClean=true');
            const {head,operations}=await readFrozen(batch);
            assert.equal(head.dropped,0);
            ownership=operations.filter(o=>o.feature==='scheduled' && o.operation.startsWith('queue-'));
            const reasons=['custom-container','custom-heap','custom-order','shared-source',
                'source-replaced','source-size-changed','source-head-changed',
                'heap-replaced','untouched','detached-container'];
            const keys=ownership.map(o=>[o.operation,o.reason,o.subject,o.route,o.count]);
            assert.deepEqual(keys.sort(),['queue-block','queue-fluid'].flatMap(op=>
                reasons.map(reason=>[op,reason,'minecraft:overworld','OWNER',1])).sort());
        }
        if(inventory){
            await batch('regionforge auto');
            assert.deepEqual(await review(),results.review);
        }
        return {first,total,detachedQuota,ownership,...joins};
    });
    results.runs[0].landed=audit(root,results.world);
});

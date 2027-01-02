// Targeted regression only. Run against a fresh, marked probe, immediate or api fixture.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
import {stepWindow,checkStepWindow} from './step-proof.mjs';
import {page,readFrozen} from './handoff-pages.mjs';

const [dir,profile,mode='probe']=process.argv.slice(2);
assert.ok(['probe','immediate','guard'].includes(mode));
const {session,save}=lab(dir,profile,mode,'handoffs');
const centers=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
const trace='regionforge handoffs';
const status='regionforge status';

await session(async({batch,until})=>{
    const initial=await page(batch,1);
    assert.equal(initial.header.recording,false);
    assert.equal(initial.header.capacity,0);
    assert.equal(initial.header.total,0);
    const compat=await batch('regionforge compat');
    assert.equal((compat.match(/feature=\w+ blockedBy=/g)||[]).length,8);
    assert.ok(compat.includes('feature=entities blockedBy='+(mode==='guard'?'regionforgeprobe':'clear')));
    await batch(['regionforge safe',...centers.map(([x,z])=>'forceload add '+x+' '+z)]);
    await until(centers.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_READY_'+i),
        s=>(s.match(/RF_READY_\d/g)||[]).length===4);
    for(const [x,z] of centers) {
        await batch(['fill '+[x,78,z,x+15,78,z+15].join(' ')+' stone',
            ...[2,5,8,11].map(d=>'summon cow '+[x+d+.5,79,z+4.5].join(' ')+
                ' {NoAI:1b,Silent:'+(d===11?'1b':'0b')+',Tags:["rf_steps"],PersistenceRequired:1b}')]);
    }

    // Bracket the observation with safe mode so ticks between console
    // commands cannot contribute any unobserved regional actor updates.
    const before=nums(await batch(status));
    await batch([trace+' start 1024','regionforge auto','rfsteps start']);
    const steps=nums(await until('rfsteps report',s=>s.includes('RF_STEP_RESULT completed=16 ')));
    assert.equal(steps.stepErrors,0);
    assert.equal(steps.workerSteps,mode==='guard'?0:16);
    const end=await batch(['regionforge safe',trace+' stop',status]);
    assert.ok(end.includes('ownerBatching='+(mode!=='immediate')+' '));
    const window=stepWindow(before,nums(end));
    checkStepWindow(window,mode!=='guard',true);
    const {rows,header}=await readFrozen(batch);
    assert.equal(header.total,window.handoffs);
    assert.equal(header.overwritten,0);
    const byType={};
    for(const e of rows) {
        assert.equal(e.phase,'entities');
        assert.equal(e.dimension,'minecraft:overworld');
        assert.equal(e.cellChunks,8);
        assert.equal(e.targetThread,'Server thread');
        assert.ok(Number.isFinite(e.resumeUs));
        assert.ok(e.region.length===2&&e.region.every(x=>Math.abs(x)===3));
        byType[e.operation]=(byType[e.operation]??0)+1;
        if(['EQUIPMENT','BREATHING'].includes(e.operation))assert.equal(e.reason,'EXTENDED_MOD_SET');
    }
    if(mode!=='guard'){
        assert.equal(byType.EQUIPMENT,window.animalTicks);
        assert.equal(byType.BREATHING,window.animalTicks);
        assert.equal(byType.STEP_EFFECT,192);
        assert.equal(byType.GAME_EVENT,80);
        assert.ok(byType.SOUND>=12);
        assert.equal(new Set(rows.map(r=>r.region.join(','))).size,4);
        assert.equal(new Set(rows.map(r=>r.targetId)).size,1);
        const plain=await batch(trace+' show 2');
        assert.equal((plain.match(/handoff #\d+ timestampMs=/g)||[]).length,2);
        assert.ok(plain.includes('handoff #'+header.total+' ')&&plain.includes('queueUs=')&&plain.includes('totalUs='));
        const resume=[...plain.matchAll(/\bresumeUs=(\S+)/g)].map(m=>Number(m[1]));
        assert.deepEqual(resume,rows.slice(0,2).map(e=>e.resumeUs));
    } else assert.equal(rows.length,0);

    await batch([trace+' start 7','regionforge auto','rfsteps cancel']);
    await until('rfsteps report',s=>s.includes('RF_STEP_RESULT completed=16 '));
    const active=await page(batch,5);
    assert.equal(active.header.recording,true);
    assert.equal(active.header.capacity,7);
    await batch(['regionforge off',trace+' stop']);
    const wrapped=await readFrozen(batch);
    assert.equal(wrapped.rows.length,mode==='guard'?0:7);
    if(mode!=='guard')assert.ok(wrapped.header.overwritten>0);
    await batch('regionforge auto');
    assert.deepEqual(await readFrozen(batch),wrapped);
    await batch([trace+' clear','regionforge safe',trace+' start 1','rfsteps start']);
    await until('rfsteps report',s=>s.includes('RF_STEP_RESULT completed=16 '));
    assert.equal((await page(batch,1)).header.total,0);
    await batch(['regionforge off',trace+' clear']);
    const cleared=await page(batch,1);
    assert.equal(cleared.header.total,0);
    assert.equal(cleared.header.recording,true);
    await batch([trace+' stop',trace+' clear','regionforge auto']);
    assert.deepEqual(await page(batch,1),initial);
    // Both worlds tick real actors. Only the primary world's gate runs on
    // the server thread when parallel dimensions are active.
    if(mode==='probe'){
        const nether='execute in minecraft:the_nether run ';
        await batch(['regionforge safe',...centers.map(([x,z])=>nether+'forceload add '+x+' '+z)]);
        await until(centers.map(([x,z],i)=>'execute in minecraft:the_nether if loaded '+x+' 149 '+z+' run say RF_NETHER_'+i),
            s=>(s.match(/RF_NETHER_\d/g)||[]).length===4);
        for(const [x,z] of centers) {
            await batch([nether+'fill '+[x,148,z,x+15,148,z+15].join(' ')+' stone',
                ...[2,5,8,11].map(d=>nether+'summon cow '+[x+d+.5,149,z+4.5].join(' ')+
                    ' {NoAI:1b,Silent:1b,PersistenceRequired:1b}')]);
        }
        const at=nums(await batch(status)).animalTicks;
        await batch([trace+' start 1024','regionforge auto']);
        await until(status,s=>nums(s).animalTicks-at>=96&&s.includes('dimensions=parallel'));
        await batch(['regionforge safe',trace+' stop']);
        const joint=await readFrozen(batch);
        assert.ok(joint.rows.every(e=>Number.isFinite(e.resumeUs)));
        const netherRows=joint.rows.filter(r=>r.dimension==='minecraft:the_nether');
        const primary=joint.rows.filter(r=>r.dimension==='minecraft:overworld');
        assert.ok(primary.length>0&&netherRows.length>0);
        assert.ok(primary.every(r=>r.targetThread==='Server thread'));
        assert.ok(netherRows.every(r=>/^RegionForge-Dimension-\d+$/.test(r.targetThread)&&r.targetId!==primary[0].targetId));
        for(const group of [primary,netherRows]) {
            assert.equal(new Set(group.map(r=>r.region.join(','))).size,4);
            for(const op of ['BREATHING','EQUIPMENT'])assert.ok(group.some(r=>r.operation===op));
        }
        console.log('Dimensions',primary.length,netherRows.length,[...new Set(joint.rows.map(r=>r.targetThread))]);
        await batch([trace+' clear','regionforge auto']);
    }
    console.log('Observed',window.handoffs,'handoffs',JSON.stringify(byType),'overwritten',wrapped.header.overwritten);
    return {window,byType,overwritten:wrapped.header.overwritten};
});
save();

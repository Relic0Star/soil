// node test/integration/mekanism-machine.mjs <fixture> <fresh profile> [strict|baseline]
// node test/integration/mekanism-machine.mjs compare <baseline.json> <strict.json>
// Mekanism 10.4.16.80, default crusher: 200 ticks at 50 J/t = 20 FE/t.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {cells} from './forge-logistics.mjs';
import {checkPowerPack,powerPolicy,reloadInventoryChunks} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';
import {comparePower,powerCommands} from './power-compare.mjs';
import {savedBlock} from './saved-block.mjs';

const machine='mekanism:crusher',inspect='rfmekmachine inspect';
const lanes=cells.map(({id,x,z})=>({id,pos:[x+8,80,z+8]}));
const fresh={input:2,output:0,progress:0,fe:0},stalled={input:1,output:2,progress:50,fe:10};
const done={input:0,output:4,progress:0,fe:210};
function read(out) {
    const rows=out.split(/\r?\n/).filter(line=>line.includes('RF_MEK_MACHINE lane=')).map(nums);
    assert.deepEqual(rows.map(r=>r.lane),lanes.map(l=>l.id),out);
    const tick=rows[0].tick;
    assert.ok(Number.isSafeInteger(tick)&&rows.every(r=>r.tick===tick));
    return {tick,machines:rows.map(({tick,...r})=>r)};
}
function check(sample,wanted) {
    assert.deepEqual(sample.machines,lanes.map(({id})=>({lane:id,...wanted})));
    return sample;
}

function checkWorking(working,n) {
    const initial=n?stalled:fresh;
    assert.deepEqual(working.machines.map(r=>r.lane),lanes.map(l=>l.id));
    for(const {lane,progress,...r} of working.machines) {
        assert.ok(Number.isInteger(progress)&&progress>initial.progress&&progress<200);
        assert.deepEqual(r,{input:initial.input,output:initial.output,fe:(n?3210:5010)-20*(progress-initial.progress)});
    }
}

async function exercise({batch,until,n},baseline) {
    const review=await powerPolicy(batch,baseline);
    if(!n)await batch(cells.map(({x,z})=>'forceload add '+x+' '+z));
    const markers=condition=>lanes.map(({id,pos})=>'execute if '+condition(pos.join(' '))+' run say RF_MEK_'+id+'_OK');
    const all=out=>lanes.every(({id})=>out.includes('[Server] RF_MEK_'+id+'_OK'));
    await until(markers(p=>'loaded '+p),all);
    if(!n)await batch(lanes.map(({pos})=>'setblock '+pos.join(' ')+' '+machine+'[facing=north]'));
    await until(markers(p=>'block '+p+' '+machine+'[facing=north]'),all);
    const sample=async action=>read(await batch('rfmekmachine '+action));
    const hold=async (start,wanted)=>read(await until(inspect,out=>check(read(out),wanted).tick-start.tick>=40));
    const initial=n?stalled:fresh;
    const before=check(await sample(n?'inspect':'feed'),initial);
    const held=await hold(before,initial);

    // A finite pulse leaves 10 FE, too little for another tick. Only after the
    // restart do we restore power, without re-inserting either stack.
    const powered=check(await sample(n?'resume':'pulse'),{...initial,fe:n?3210:5010});
    const working=read(await until([inspect,...markers(p=>'block '+p+' '+machine+'[active=true]')],
        out=>all(out)&&read(out).machines.every(r=>r.progress>initial.progress&&r.output===initial.output)));
    checkWorking(working,n);
    const target=n?done:stalled;
    const after=check(read(await until(inspect,out=>read(out).machines.every(r=>r.fe<=target.fe))),target);
    assert.ok(after.tick-powered.tick>=(n?150:250),'Machine advanced faster than game ticks');
    const stable=await hold(after,target);
    // Losing ticking status can precede block entity removal. Keep tickets off
    // until all four original crushers have actually left their chunks.
    let detached=null;
    const reloadedChunks=n?0:await reloadInventoryChunks(batch,until,false,async()=>{
        const out=await until('rfmekmachine detached',s=>s.includes('RF_MEK_DETACHED removed=4 unloaded=4 '),40000);
        detached=nums(out.split(/\r?\n/).find(s=>s.includes('RF_MEK_DETACHED ')));
    });
    const final=check(await sample(n?'inspect':'reloaded'),target);
    const result={reopened:!!n,reloadedChunks,...review,before,held,powered,working,after,stable,detached,final};
    if(baseline)return result;
    const {errors,hopperTransfers,joinedMachineTicks}=nums(await batch('regionforge status'));
    assert.deepEqual([errors,hopperTransfers,joinedMachineTicks],[0,0,0]);
    return {...result,errors,hopperTransfers,joinedMachineTicks};
}

// Check the saved stacks independently of the live Forge views, including
// the empty battery slot, the exact shipment tag and stored energy in joules.
function audit(save) {
    const machines=lanes.map(({id,pos})=>{
        const [x,y,z]=pos,chunk=save.read('','region',x>>4,z>>4);
        assert.equal(savedBlock(chunk,x,y,z).Name,machine);
        const found=chunk.block_entities.filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(found.length,1,pos.join(' '));
        const b=found[0];
        assert.equal(b.id,machine);
        return {id,pos,items:b.Items,energy:b.EnergyContainers,progress:b.progress};
    });
    for(const chunk of save.entityChunks())for(const e of chunk.Entities)
        if(e.id==='minecraft:item')assert.ok(!e.Item?.tag?.shipment&&!['minecraft:sandstone','minecraft:sand'].includes(e.Item?.id));
    return machines;
}

function verifyRun(run,n) {
    assert.deepEqual([run.reopened,run.reloadedChunks],[!!n,n?0:4]);
    const {before,held,powered,working,after,stable,detached,final}=run;
    const initial=n?stalled:fresh;
    for(const sample of [before,held])check(sample,initial);
    check(powered,{...initial,fe:n?3210:5010});
    checkWorking(working,n);
    for(const sample of [after,stable,final])check(sample,n?done:stalled);
    if(n)assert.equal(detached,null);
    else assert.deepEqual([detached.removed,detached.unloaded],[4,4]);
    const ticks=[before,held,powered,working,after,stable,...(n?[]:[detached]),final].map(s=>s.tick);
    assert.ok(ticks.every((t,i)=>Number.isSafeInteger(t)&&t>=0&&(!i||t>=ticks[i-1])));
    assert.ok(held.tick-before.tick>=40 && stable.tick-after.tick>=40);
    for(const r of working.machines) {
        const elapsed=r.progress-initial.progress;
        assert.ok(working.tick-powered.tick>=elapsed && after.tick-working.tick>=(n?150:250)-elapsed);
    }
    assert.deepEqual(run.audit,lanes.map(({id,pos})=>{
        const items=n?[]:[{Slot:0,Item:{id:'minecraft:sandstone',Count:1,tag:{shipment:'crusher-'+id}}}];
        items.push({Slot:1,Item:{id:'minecraft:sand',Count:n?4:2}});
        return {id,pos,items,energy:[{Container:0,stored:n?'525':'25'}],progress:n?0:50};
    }));
}

export function compare(base,strict) {
    comparePower(base,strict);
    for(const report of [base,strict]) {
        assert.equal(report.world,'rf-mekmachine-'+report.profile);
        report.runs.forEach(verifyRun);
    }
    assert.deepEqual(base.runs.map(r=>r.audit),strict.runs.map(r=>r.audit));
}

function regular(props) {
    const stat=fs.lstatSync(props);
    assert.ok(stat.isFile()&&stat.nlink===1);
}
async function main([folder,profile,mode,...rest]) {
    assert.ok(folder&&profile&&!rest.length);
    if(folder==='compare') {
        assert.ok(mode,'Expected a baseline and a strict report');
        compare(...[profile,mode].map(f=>JSON.parse(fs.readFileSync(f,'utf8'))));
        console.log('PASS Mekanism baseline and strict production match on both boots');
        return;
    }
    mode??='strict';
    assert.ok(['strict','baseline'].includes(mode)&&/^[a-z0-9-]{1,30}$/.test(profile));
    const baseline=mode==='baseline';
    const root=fs.realpathSync(folder),props=path.join(root,'server.properties'),logs=path.join(root,'test-results');
    checkPowerPack(root,baseline);
    const commands=powerCommands(root,baseline);
    regular(props);
    if(fs.existsSync(logs))assert.ok(fs.lstatSync(logs).isDirectory());
    for(const suffix of ['.log','-1.log','.json'])
        assert.ok(!fs.existsSync(path.join(logs,'rf-mekmachine-'+profile+suffix)),'Use a fresh profile');
    const {openTestSave}=await import('./anvil.mjs');
    const original=fs.readFileSync(props);
    try {
        const {session,save,results}=lab(root,profile,mode,'mekmachine');
        results.commands=commands;
        for(let n=0;n<2;n++) {
            await session(context=>exercise(context,baseline));
            checkPowerPack(root,baseline);
            results.runs[n].audit=audit(openTestSave(root,results.world));
            verifyRun(results.runs[n],n);
        }
        assert.deepEqual(results.runs[1].before.machines,results.runs[0].final.machines);
        save();
    } finally {
        regular(props);
        fs.writeFileSync(props,original);
    }
}
if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url))await main(process.argv.slice(2));

// node test/integration/crusher-pipe.mjs <power fixture> <fresh profile> [strict|baseline]
// node test/integration/crusher-pipe.mjs compare <baseline.json> <strict.json>
// Uses the existing fixed-world power probe. Only the crusher makes new sand.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {cells} from './forge-logistics.mjs';
import {checkPowerPack,powerPolicy,reloadInventoryChunks} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';
import {comparePower,powerCommands} from './power-compare.mjs';
import {savedBlock} from './saved-block.mjs';

const crusher='mekanism:crusher',pipe='pipez:item_pipe',barrel='minecraft:barrel';
const sand='minecraft:sand',stone='minecraft:cobblestone';
const inspect='rfmekmachine inspect',pos=p=>p.join(' ');
// With the front facing north, Mekanism's relative RIGHT is west. The extractor faces east.
const lanes=cells.map(({id,x,z})=>{
    const at=dx=>[x+dx,80,z+8];
    return {id,machine:at(8),pipes:Array.from({length:9},(_,i)=>at(7-i)),sink:at(-2)};
});
const straight=pipe+'[east=true,west=true,has_data=false]';
const extractor=pipe+'[east=true,west=true,has_data=true]{ExtractingSides:[0b,0b,0b,0b,0b,1b]}';
const blockers=Array.from({length:26},(_,i)=>({Slot:i+1,id:stone,Count:64}));
const fresh={input:2,output:0,progress:0,fe:0},blocked={input:1,output:1,progress:50,fe:10};
const drained={...blocked,output:0},done={input:0,output:0,progress:0,fe:210};

// The original 63 sand never leave slot 0. The only release command removes cobblestone.
function inventory(delivered){
    return [{Slot:0,id:sand,Count:delivered?64:63},...(delivered<2?blockers:[{Slot:1,id:sand,Count:delivered-1}])];
}
function check(sample,wanted){
    assert.deepEqual(sample.machines,lanes.map(({id})=>({lane:id,...wanted})));
    return sample;
}
function verifyRun(run,n){
    const {before,held,released,powered,working,after,stable,detached,final,audit}=run;
    const start=n?drained:fresh,target=n?done:blocked;
    assert.deepEqual([run.reopened,run.reloadedChunks],[!!n,n?0:8]);
    for(const sample of [before,held])check(sample,n?blocked:fresh);
    if(n){
        check(released,drained);
        assert.equal(detached,null);
    }else{
        assert.equal(released,null);
        assert.deepEqual([detached.removed,detached.unloaded],[4,4]);
    }
    check(powered,{...start,fe:n?3210:5010});
    for(const sample of [after,stable,final])check(sample,target);
    const ticks=[before,held,...(n?[released]:[]),powered,working,after,stable,...(n?[]:[detached]),final].map(s=>s.tick);
    assert.ok(ticks.every((t,i)=>Number.isSafeInteger(t)&&t>=0&&(!i||t>=ticks[i-1])));
    assert.ok(held.tick-before.tick>=40&&stable.tick-after.tick>=40);
    assert.deepEqual(working.machines.map(m=>m.lane),lanes.map(l=>l.id));
    for(const {lane,progress,...r} of working.machines){
        const elapsed=progress-start.progress;
        assert.ok(Number.isInteger(progress)&&elapsed>0&&progress<200);
        assert.deepEqual(r,{input:start.input,output:0,fe:(n?3210:5010)-20*elapsed});
        assert.ok(working.tick-powered.tick>=elapsed&&after.tick-working.tick>=(n?150:250)-elapsed);
    }
    assert.deepEqual(audit,{
        chunks:8,pipes:36,drops:0,sandstone:n?0:4,retainedSand:n?0:4,seededSand:252,
        physicalSand:n?268:256,deliveredSand:n?16:4,cobblestone:n?0:6656,
        lanes:lanes.map(({id,machine,sink})=>({
            id,machine,sink,progress:n?0:50,energy:[{Container:0,stored:n?'525':'25'}],
            // Transmission 6 is items. Relative sides 2 and 4 are RIGHT and TOP.
            itemSides:{side0:1,side1:1,side2:4,side3:8,side4:1,side5:1},eject:0,topEnergy:1,
            items:n?[]:[{Slot:0,Item:{id:'minecraft:sandstone',Count:1,tag:{shipment:'crusher-'+id}}},
                {Slot:1,Item:{id:sand,Count:1}}],
            extracting:[0,0,0,0,0,1],disconnected:[0,0,0,0,0,0],upgrades:[],receiver:inventory(n?4:1)
        }))
    });
}

export function compare(base,strict){
    comparePower(base,strict);
    for(const report of [base,strict]){
        assert.equal(report.world,'rf-mekmachine-'+report.profile);
        report.runs.forEach(verifyRun);
        assert.deepEqual(report.runs[1].before.machines,report.runs[0].final.machines);
    }
    assert.deepEqual(base.runs.map(r=>r.audit),strict.runs.map(r=>r.audit));
}

function auditSave(save){
    const chunks=new Map();
    function at(p,id,hasEntity=true){
        const [x,y,z]=p,key=[x>>4,z>>4].join(',');
        if(!chunks.has(key))chunks.set(key,save.read('','region',x>>4,z>>4));
        const chunk=chunks.get(key),state=savedBlock(chunk,x,y,z);
        assert.equal(state.Name,id,pos(p));
        if(id===crusher)assert.equal(state.Properties.facing,'north');
        if(id===pipe){
            for(const direction of ['east','west','north','south','up','down'])
                assert.equal(state.Properties[direction],String(['east','west'].includes(direction)),pos(p));
            assert.equal(state.Properties.has_data,String(hasEntity),pos(p));
        }
        const found=chunk.block_entities.filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(found.length,hasEntity?1:0,pos(p));
        if(hasEntity)assert.equal(found[0].id,id,pos(p));
        return found[0];
    }
    let pipes=0,drops=0,physicalSand=0,retainedSand=0,sandstone=0,cobblestone=0;
    const lines=lanes.map(({id,machine,pipes:route,sink})=>{
        const b=at(machine,crusher),head=at(route[0],pipe);
        for(const p of route.slice(1))at(p,pipe,false);
        pipes+=route.length;
        assert.ok(Array.isArray(b.Items),'Missing crusher inventory at '+pos(machine));
        const items=b.Items;
        for(const {Slot,Item} of items){
            if(Slot===0)sandstone+=Item.Count;
            if(Slot===1)retainedSand+=Item.Count;
        }
        const receiver=at(sink,barrel).Items.slice().sort((a,b)=>a.Slot-b.Slot);
        for(const item of receiver){
            if(item.id===sand)physicalSand+=item.Count;
            if(item.id===stone)cobblestone+=item.Count;
        }
        return {id,machine,sink,items,progress:b.progress,energy:b.EnergyContainers,
            itemSides:b.componentConfig.config6,eject:b.componentConfig.eject6,topEnergy:b.componentConfig.config0.side4,
            extracting:head.ExtractingSides,disconnected:head.DisconnectedSides,upgrades:head.Upgrades,receiver};
    });
    for(const chunk of save.entityChunks())for(const e of chunk.Entities)
        if(e.id==='minecraft:item'&&(e.Item?.tag?.shipment||[sand,stone,'minecraft:sandstone'].includes(e.Item?.id)))drops++;
    const seededSand=63*lanes.length,deliveredSand=physicalSand-seededSand;
    assert.equal(sandstone*2+retainedSand+deliveredSand,16,'Sandstone and sand do not balance');
    return {chunks:chunks.size,pipes,drops,sandstone,retainedSand,seededSand,physicalSand,deliveredSand,cobblestone,lanes:lines};
}

function read(out){
    const rows=out.split(/\r?\n/).filter(s=>s.includes('RF_MEK_MACHINE lane=')).map(nums);
    assert.deepEqual(rows.map(r=>r.lane),lanes.map(l=>l.id),out);
    const tick=rows[0].tick;
    assert.ok(Number.isSafeInteger(tick)&&rows.every(r=>r.tick===tick));
    return {tick,machines:rows.map(({tick,...row})=>row)};
}
const receiver=delivered=>barrel+'{Items:['+inventory(delivered).map(({Slot,id,Count})=>
    '{Slot:'+Slot+'b,id:"'+id+'",Count:'+Count+'b}').join(',')+']}';
function connected({machine,pipes,sink},delivered){
    // The block predicate checks containment. auditSave checks the precise
    // extraction side and exact slot list after each shutdown.
    return ['if block '+pos(machine)+' '+crusher+'[facing=north]{componentConfig:{config6:{side2:4,side4:1},eject6:0b}}',
        ...pipes.map((p,i)=>'if block '+pos(p)+' '+(i?straight:extractor)),
        'if block '+pos(sink)+' '+receiver(delivered),'unless data block '+pos(sink)+' Items['+inventory(delivered).length+']'].join(' ');
}
async function exercise({n,batch,until},baseline){
    const review=await powerPolicy(batch,baseline);
    const marker=id=>'RF_CRUSHER_PIPE_'+id+'_OK';
    const commands=condition=>lanes.map(l=>'execute '+condition(l)+' run say '+marker(l.id));
    const all=out=>lanes.every(l=>out.includes('[Server] '+marker(l.id)));
    const observe=condition=>until(commands(condition),all,40000);
    const loaded=()=>observe(l=>'if loaded '+pos(l.machine)+' if loaded '+pos(l.sink));
    const checkLine=async delivered=>{
        await observe(l=>connected(l,delivered));
        // A list inside "if block" matches out of order. Read the extractor
        // data itself so a reversed or additional extraction side fails live.
        const out=await batch(lanes.map(l=>'data get block '+pos(l.pipes[0])+' ExtractingSides'));
        for(const {pipes} of lanes){
            const prefix=pipes[0].join(', ')+' has the following block data: ';
            const line=out.split(/\r?\n/).find(s=>s.includes(prefix));
            assert.ok(line,'Missing Pipez head at '+pos(pipes[0]));
            assert.match(line.split(prefix)[1].replaceAll(' ',''),/^\[(?:B;)?0b,0b,0b,0b,0b,1b\]$/i);
        }
    };
    const westTickets=action=>batch(lanes.map(({sink:[x,y,z]})=>'forceload '+action+' '+x+' '+z));
    if(!n)await batch(cells.map(({x,z})=>'forceload add '+[x-16,z,x+15,z+15].join(' ')));
    await loaded();
    if(!n)await batch(lanes.flatMap(({machine,pipes,sink})=>[
        'setblock '+pos(machine)+' '+crusher+'[facing=north]','setblock '+pos(sink)+' '+receiver(0),
        ...pipes.slice(1).reverse().map(p=>'setblock '+pos(p)+' '+straight),
        'setblock '+pos(pipes[0])+' '+extractor
    ]));
    await checkLine(n?1:0);
    const sample=async action=>read(await batch('rfmekmachine '+action));
    const hold=async (start,wanted)=>read(await until(inspect,out=>check(read(out),wanted).tick-start.tick>=40));
    const reach=async wanted=>check(read(await until(inspect,out=>read(out).machines.every(r=>
        r.input===wanted.input&&r.output===wanted.output&&r.progress===wanted.progress&&r.fe===wanted.fe))),wanted);
    const initial=n?blocked:fresh;
    const before=check(await sample(n?'inspect':'feed'),initial);
    const held=await hold(before,initial);
    await checkLine(n?1:0);
    let released=null;
    if(n){
        // Collect the retained output at 10 FE before resuming the second recipe.
        await batch(lanes.map(l=>'data remove block '+pos(l.sink)+' Items[{id:"'+stone+'",Count:64b}]'));
        released=await reach(drained);
        await checkLine(2);
    }
    const start=n?drained:fresh,target=n?done:blocked;
    const powered=check(await sample(n?'resume':'pulse'),{...start,fe:n?3210:5010});
    const active=commands(l=>'if block '+pos(l.machine)+' '+crusher+'[active=true]');
    const working=read(await until([inspect,...active],out=>all(out)&&read(out).machines.every(r=>
        r.progress>start.progress&&r.progress<200&&r.input===start.input&&r.output===0)));
    const after=await reach(target);
    await checkLine(n?4:1);
    const stable=await hold(after,target);
    let detached=null,reloadedChunks=0;
    if(!n){
        // The shared helper manages the machine chunks. These lines run into their western neighbours.
        await westTickets('remove');
        reloadedChunks=await reloadInventoryChunks(batch,until,false,async()=>{
            await observe(l=>'unless loaded '+pos(l.sink)+' unless loaded '+pos(l.machine));
            const out=await until('rfmekmachine detached',s=>s.includes('RF_MEK_DETACHED removed=4 unloaded=4 '),40000);
            detached=nums(out.split(/\r?\n/).find(s=>s.includes('RF_MEK_DETACHED ')));
        });
        await westTickets('add');
        await loaded();
        reloadedChunks+=lanes.length;
    }
    const final=check(await sample(n?'inspect':'reloaded'),target);
    await checkLine(n?4:1);
    const run={reopened:!!n,reloadedChunks,...review,before,held,released,powered,working,after,stable,detached,final};
    if(baseline)return run;
    const {errors,hopperTransfers,joinedMachineTicks}=nums(await batch('regionforge status'));
    assert.deepEqual([errors,hopperTransfers,joinedMachineTicks],[0,0,0]);
    return {...run,errors,hopperTransfers,joinedMachineTicks};
}

async function main([folder,profile,mode,...extra]){
    assert.ok(folder&&profile&&!extra.length);
    if(folder==='compare'){
        assert.ok(mode);
        compare(...[profile,mode].map(f=>JSON.parse(fs.readFileSync(f,'utf8'))));
        console.log('PASS Mekanism to Pipez baseline and strict production match on both boots');
        return;
    }
    mode??='strict';
    assert.ok(['baseline','strict'].includes(mode)&&/^[a-z0-9-]{1,30}$/.test(profile));
    const root=fs.realpathSync(folder),baseline=mode==='baseline';
    const props=path.join(root,'server.properties'),logs=path.join(root,'test-results');
    const regular=file=>{const st=fs.lstatSync(file);assert.ok(st.isFile()&&st.nlink===1)};
    checkPowerPack(root,baseline);
    const commands=powerCommands(root,baseline);
    regular(props);
    regular(path.join(root,'eula.txt'));
    if(fs.existsSync(logs))assert.ok(fs.lstatSync(logs).isDirectory());
    for(const suffix of ['.log','-1.log','.json'])
        assert.ok(!fs.existsSync(path.join(logs,'rf-mekmachine-'+profile+suffix)),'Use a fresh profile');
    const {openTestSave}=await import('./anvil.mjs');
    const original=fs.readFileSync(props);
    try{
        const {session,save,results}=lab(root,profile,mode,'mekmachine');
        results.commands=commands;
        for(let n=0;n<2;n++){
            await session(context=>exercise(context,baseline));
            checkPowerPack(root,baseline);
            const run=results.runs[n];
            run.audit=auditSave(openTestSave(root,results.world));
            verifyRun(run,n);
        }
        assert.deepEqual(results.runs[1].before.machines,results.runs[0].final.machines);
        save();
    }finally{
        regular(props);
        fs.writeFileSync(props,original);
    }
}
if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url))await main(process.argv.slice(2));

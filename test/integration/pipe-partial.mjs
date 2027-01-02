// node test/integration/pipe-partial.mjs <fixture> <fresh profile> [strict|baseline]
// node test/integration/pipe-partial.mjs compare <baseline.json> <strict.json>
// The receiver starts two items short of full. On restart only cobblestone is removed.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {cargo,cells,core,verifySlots} from './forge-logistics.mjs';
import {checkInventoryPack,inventoryJars,inventoryPolicy,reloadInventoryChunks,verifyInventoryPolicy} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';
import {savedBlock} from './saved-block.mjs';

const stages=['partial','delivered'];
const lines=cells.map(({id,x,z})=>({id,from:[x+15,81,z+4],pipe:[x+16,81,z+4],to:[x+17,81,z+4]}));
const pos=p=>p.join(' ');
const barrel='minecraft:barrel',pipeId='pipez:item_pipe',stone='minecraft:cobblestone';
const pipeState=pipeId+'[has_data=true,west=true,east=true]{ExtractingSides:[0b,0b,0b,0b,1b,0b]}';
const blockers=Array.from({length:26},(_,i)=>({Slot:i+1,id:stone,Count:64}));
const withoutSlot=({Slot,...item})=>item;

function stock(id,stage){
    const original=cargo(id),[first,...other]=original;
    const rest=[{...first,Count:first.Count-2},...other];
    const seed={...first,Count:stage==='initial'?62:64};
    // Pipez chooses the order of the last three stacks. Preserve the actual slots in the report.
    const source=stage==='initial'?original:stage==='partial'?rest:[];
    const receiver=[seed,...(stage==='delivered'?rest.map(withoutSlot):blockers)];
    return {source,receiver};
}

// Recheck both saved reports independently, including the 62 pre-existing rice per line.
function ledger(stage,chunks,drops,inventories){
    assert.ok(stages.includes(stage));
    assert.equal(chunks,8);
    assert.equal(drops,0,'Dropped cargo or filler');
    assert.deepEqual(inventories.map(l=>l.id),lines.map(l=>l.id));
    const count=items=>items.reduce((n,item)=>n+item.Count,0);
    const seeded=62*lines.length;
    let queued=0,delivered=-seeded,filler=0;
    const checked=inventories.map(({id,source,receiver})=>{
        const expected=stock(id,stage);
        source=verifySlots(source,expected.source);
        receiver=receiver.slice().sort((a,b)=>a.Slot-b.Slot);
        if(stage==='partial')assert.deepEqual(receiver,expected.receiver);
        else {
            assert.deepEqual(receiver.map(s=>s.Slot),[0,1,2,3]);
            const rest=receiver.slice(1).map(withoutSlot).sort((a,b)=>a.tag.route.serial.localeCompare(b.tag.route.serial));
            assert.deepEqual([receiver[0],...rest],expected.receiver);
        }
        queued+=count(source);
        delivered+=count(receiver.filter(s=>s.id!==stone));
        filler+=count(receiver.filter(s=>s.id===stone));
        return {id,source,receiver};
    });
    assert.deepEqual([queued,delivered,filler],stage==='partial'?[28,8,6656]:[0,36,0]);
    return {stage,chunks,drops,seeded,queued,delivered,filler,inventories:checked};
}

export function auditPartial(save,stage){
    const chunks=new Map();
    function at(p,id){
        const [x,y,z]=p,key=[x>>4,z>>4].join(',');
        if(!chunks.has(key))chunks.set(key,save.read('','region',x>>4,z>>4));
        const chunk=chunks.get(key),state=savedBlock(chunk,x,y,z);
        assert.equal(state.Name,id,pos(p));
        const found=chunk.block_entities.filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(found.length,1,pos(p));
        assert.equal(found[0].id,id,pos(p));
        if(id===pipeId)for(const key of ['west','east','has_data'])assert.equal(state.Properties[key],'true');
        return found[0];
    }
    const inventories=lines.map(({id,from,pipe,to})=>{
        const link=at(pipe,pipeId);
        assert.deepEqual(link.ExtractingSides,[0,0,0,0,1,0]);
        assert.deepEqual(link.DisconnectedSides,[0,0,0,0,0,0]);
        assert.deepEqual(link.Upgrades,[]);
        return {id,source:at(from,barrel).Items,receiver:at(to,barrel).Items};
    });
    let drops=0;
    for(const chunk of save.entityChunks())for(const e of chunk.Entities)
        if(e.id==='minecraft:item'&&(e.Item?.tag?.route||[stone,'farmersdelight:rice','minecraft:paper'].includes(e.Item?.id)))drops++;
    return ledger(stage,chunks.size,drops,inventories);
}

export function compare(base,strict){
    assert.deepEqual([base.mode,strict.mode],['baseline','strict']);
    const {[core]:soil,'regionforgeprobe.jar':probe,...pack}=strict.sha256;
    assert.deepEqual(Object.keys(pack).sort(),inventoryJars);
    for(const hash of [soil,probe,...Object.values(pack)])assert.match(hash,/^[0-9a-f]{64}$/);
    assert.deepEqual(base.sha256,pack);
    for(const report of [base,strict]){
        assert.deepEqual(report.runs.map(r=>r.reopened),[false,true]);
        assert.deepEqual(report.runs.map(r=>r.reloadedChunks),[8,0]);
        for(const [n,run] of report.runs.entries()){
            assert.ok(Number.isSafeInteger(run.blockedTicks)&&run.blockedTicks>=40);
            if(report===base)assert.deepEqual([run.policy,run.blockedMods],[null,[]]);
            else {
                verifyInventoryPolicy(run.policy,run.blockedMods);
                assert.deepEqual([run.errors,run.hopperTransfers,run.joinedMachineTicks],[0,0,0]);
            }
            const {chunks,drops,inventories}=run.audit;
            assert.deepEqual(run.audit,ledger(stages[n],chunks,drops,inventories));
        }
    }
    assert.deepEqual(strict.runs.map(r=>r.audit),base.runs.map(r=>r.audit));
}

const snbt=({Slot,id,Count,tag})=>'{'+(Slot===undefined?'':'Slot:'+Slot+'b,')+'id:"'+id+'",Count:'+Count+'b'+
    (tag?',tag:'+JSON.stringify(tag):'')+'}';
const contents=items=>barrel+'{Items:['+items.map(snbt).join(',')+']}';
const has=(p,items)=>'if block '+pos(p)+' '+contents(items)+' unless data block '+pos(p)+' Items['+items.length+']';

async function observe(until,stage){
    const checks=lines.map(({id,from,pipe,to})=>{
        const marker='RF_PARTIAL_'+stage+'_'+id+'_OK';
        let condition='if loaded '+pos(from)+' if loaded '+pos(to);
        if(stage!=='ready'){
            const {source,receiver}=stock(id,stage);
            condition+=' if block '+pos(pipe)+' '+(stage==='initial'?'minecraft:air':pipeState)+
                ' '+has(from,source)+' '+has(to,receiver);
        }
        return {marker,command:'execute '+condition+' run say '+marker};
    });
    await until(checks.map(c=>c.command),out=>checks.every(c=>out.includes('[Server] '+c.marker)),30000);
}

async function exercise({n,batch,until},baseline){
    const review=await inventoryPolicy(batch,baseline);
    if(!n)await batch(cells.map(({x,z})=>'forceload add '+[x,z,x+31,z+15].join(' ')));
    await observe(until,'ready');
    if(!n){
        await batch(lines.flatMap(({id,from,to})=>{
            const {source,receiver}=stock(id,'initial');
            return ['setblock '+pos(to)+' '+contents(receiver),'setblock '+pos(from)+' '+contents(source)];
        }));
        await observe(until,'initial');
        await batch(lines.map(({pipe})=>'setblock '+pos(pipe)+' '+pipeState));
    }
    const waitTicks=async ticks=>{
        const time=out=>Number(out.match(/The time is (\d+)/)?.[1]);
        const start=time(await batch('time query gametime'));
        assert.ok(Number.isSafeInteger(start));
        let elapsed;
        await until('time query gametime',out=>(elapsed=time(out)-start)>=ticks);
        return elapsed;
    };
    await observe(until,'partial');
    const blockedTicks=await waitTicks(40);
    await observe(until,'partial');
    let reloadedChunks=0;
    if(!n){
        reloadedChunks=await reloadInventoryChunks(batch,until,true);
        await observe(until,'partial');
    }else{
        // Keep the original pipe and both barrels. No cargo stack is replaced or refilled.
        await batch(lines.map(({to})=>'data remove block '+pos(to)+' Items[{id:"'+stone+'",Count:64b}]'));
        await observe(until,'delivered');
        await waitTicks(25);
        await observe(until,'delivered');
    }
    const run={reopened:!!n,reloadedChunks,blockedTicks,...review};
    if(baseline)return run;
    const {errors,hopperTransfers,joinedMachineTicks}=nums(await batch('regionforge status'));
    assert.deepEqual([errors,hopperTransfers,joinedMachineTicks],[0,0,0]);
    return {...run,errors,hopperTransfers,joinedMachineTicks};
}

async function run(folder,profile,mode='strict'){
    assert.ok(['baseline','strict'].includes(mode));
    assert.match(profile,/^[a-z0-9-]{1,30}$/);
    const root=fs.realpathSync(folder),baseline=mode==='baseline';
    const props=path.join(root,'server.properties'),logs=path.join(root,'test-results');
    const regular=file=>{const st=fs.lstatSync(file);assert.ok(st.isFile()&&st.nlink===1)};
    checkInventoryPack(root,baseline);
    regular(props);
    regular(path.join(root,'eula.txt'));
    if(fs.existsSync(logs))assert.ok(fs.lstatSync(logs).isDirectory());
    for(const suffix of ['.log','-1.log','.json'])
        assert.ok(!fs.existsSync(path.join(logs,'rf-pipepartial-'+profile+suffix)),'Use a fresh profile');
    const {openTestSave}=await import('./anvil.mjs');
    const original=fs.readFileSync(props);
    try{
        const {session,save,results}=lab(root,profile,mode,'pipepartial');
        for(const stage of stages){
            await session(context=>exercise(context,baseline));
            checkInventoryPack(root,baseline);
            results.runs.at(-1).audit=auditPartial(openTestSave(root,results.world),stage);
        }
        save();
    }finally{
        regular(props);
        fs.writeFileSync(props,original);
    }
}

if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)){
    const [folder,profile,mode,...extra]=process.argv.slice(2);
    assert.ok(folder&&profile&&!extra.length);
    if(folder==='compare'){
        assert.ok(mode);
        compare(...[profile,mode].map(file=>JSON.parse(fs.readFileSync(file,'utf8'))));
        console.log('PASS Pipez partial and completed transfers match on both saved worlds');
    }else await run(folder,profile,mode);
}

// node test/integration/pipe-transfer.mjs <fixture> <fresh profile> [strict|baseline]
// node test/integration/pipe-transfer.mjs compare <baseline.json> <strict.json>
// Only the vanilla source receives cargo from commands. Pipez must fill the modded destination.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {openTestSave} from './anvil.mjs';
import {cells,cargo} from './forge-logistics.mjs';
import {checkInventoryPack,inventoryJars,inventoryPolicy,reloadInventoryChunks,verifyInventoryPolicy} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';
import {savedBlock} from './saved-block.mjs';

const shipment=(id,n)=>cargo(id).map(s=>({...s,tag:{...s.tag,batch:'pipe-'+n}}));
const delivered=(id,n)=>Array.from({length:n+1},(_,i)=>shipment(id,i)).flat();
function verifyItems(id,n,items){
    const wanted=delivered(id,n);
    assert.equal(items.length,wanted.length);
    assert.equal(new Set(items.map(s=>s.Slot)).size,items.length);
    for(const item of items)assert.ok(Number.isInteger(item.Slot)&&item.Slot>=0&&item.Slot<27);
    for(const {Slot,...s} of wanted){
        const matches=items.filter(i=>i.tag?.batch===s.tag.batch&&i.tag.route?.serial===s.tag.route.serial);
        assert.equal(matches.length,1,id+' '+s.tag.batch+' '+s.tag.route.serial);
        assert.deepEqual(matches[0],{...s,Slot:matches[0].Slot,realCount:s.Count});
    }
}

export function compare(before,after){
    assert.deepEqual([before.mode,after.mode,before.runs.length,after.runs.length],['baseline','strict',2,2]);
    const {['regionforge-1.20.1-0.5.9.jar']:core,'regionforgeprobe.jar':probe,...pack}=after.sha256;
    assert.deepEqual(Object.keys(pack).sort(),inventoryJars);
    for(const hash of [core,probe,...Object.values(pack)])assert.match(hash,/^[0-9a-f]{64}$/);
    assert.deepEqual(before.sha256,pack);
    for(const report of [before,after]){
        assert.deepEqual(report.runs.map(r=>r.reopened),[false,true]);
        assert.deepEqual(report.runs.map(r=>r.reloadedChunks),[8,0]);
        assert.ok(Number.isSafeInteger(report.runs[0].blockedTicks)&&report.runs[0].blockedTicks>=40);
        assert.equal(report.runs[1].blockedTicks,0);
        assert.deepEqual(report.runs.map(r=>r.audit.count),[36,72]);
        assert.deepEqual(report.runs.map(r=>r.audit.chunks),[8,8]);
        for(const [n,r] of report.runs.entries()){
            if(report===before)assert.deepEqual([r.policy,r.blockedMods],[null,[]]);
            else {
                verifyInventoryPolicy(r.policy,r.blockedMods);
                assert.deepEqual([r.errors,r.hopperTransfers,r.joinedMachineTicks],[0,0,0]);
            }
            assert.deepEqual(r.audit.inventories.map(l=>l.id),cells.map(l=>l.id));
            for(const {id,items} of r.audit.inventories)verifyItems(id,n,items);
        }
    }
    assert.deepEqual(after.runs.map(r=>r.audit),before.runs.map(r=>r.audit));
}

const lanes=cells.map(({id,x,z})=>({id,from:[x+15,81,z+4],pipe:[x+16,81,z+4],to:[x+17,81,z+4]}));
const pos=p=>p.join(' ');
const pipeId='pipez:item_pipe',barrel='sophisticatedstorage:barrel';
const pipeState=pipeId+'[has_data=true,west=true,east=true]';
// Pipez 1.2.26 stores a list of six byte tags in Direction order. Only WEST extracts.
const extract='{ExtractingSides:[0b,0b,0b,0b,1b,0b]}';
const inventory='storageWrapper.contents.inventory.Items';
const snbt=({Slot,id,Count,tag},target)=>'{'+(target?'realCount:'+Count:'Slot:'+Slot+'b')+
    ',id:"'+id+'",Count:'+Count+'b,tag:'+JSON.stringify(tag)+'}';
const input=(id,n)=>'['+shipment(id,n).map(s=>snbt(s,false)).join(',')+']';
const full='minecraft:barrel{Items:['+Array.from({length:27},(_,i)=>
    '{Slot:'+i+'b,id:"minecraft:cobblestone",Count:64b}').join(',')+']}';

async function reach(until,conditions){
    const labels=conditions.map((_,i)=>'RF_PIPE_'+i+'_OK');
    await until(conditions.map((s,i)=>'execute '+s+' run say '+labels[i]),
        out=>labels.every(label=>out.includes('[Server] '+label)),30000);
}

function arrived({id,from,pipe,to},n){
    const sink=pos(to)+' '+inventory,items=delivered(id,n);
    return ['if block '+pos(from)+' minecraft:barrel unless data block '+pos(from)+' Items[0]',
        'if block '+pos(pipe)+' '+pipeState+extract+' if block '+pos(to)+' '+barrel,
        ...items.map(s=>'if data block '+sink+'['+snbt(s,true)+']'),
        'unless data block '+sink+'['+items.length+']'];
}

async function exercise({batch,until,n},baseline){
    const review=await inventoryPolicy(batch,baseline);
    if(!n)await batch(cells.map(({x,z})=>'forceload add '+[x,z,x+31,z+15].join(' ')));
    await reach(until,lanes.flatMap(l=>[l.from,l.to].map(p=>'if loaded '+pos(p))));
    const check=round=>reach(until,lanes.flatMap(l=>arrived(l,round)));
    const waitTicks=async ticks=>{
        const time=out=>Number(out.match(/The time is (\d+)/)?.[1]);
        const start=time(await batch('time query gametime'));
        assert.ok(Number.isSafeInteger(start));
        let elapsed;
        await until('time query gametime',out=>(elapsed=time(out)-start)>=ticks);
        return elapsed;
    };
    let blockedTicks=0;
    if(!n){
        await batch(lanes.flatMap(({id,from,to})=>['setblock '+pos(to)+' '+full,
            'setblock '+pos(from)+' minecraft:barrel{Items:'+input(id,n)+'}']));
        const blocked=state=>reach(until,lanes.flatMap(({id,from,to,pipe})=>[
            'if block '+pos(pipe)+' '+state+' if block '+pos(to)+' '+full,
            'unless data block '+pos(from)+' Items[3]',
            ...shipment(id,n).map(s=>'if data block '+pos(from)+' Items['+snbt(s,false)+']')]));
        await blocked('air');
        await batch(lanes.map(l=>'setblock '+pos(l.pipe)+' '+pipeState+extract));
        await blocked(pipeState+extract);
        blockedTicks=await waitTicks(40);
        await blocked(pipeState+extract);
        // Replace the full receiver in place. The active pipe must discover
        // a new sided capability without re-placing the pipe or refilling the source.
        await batch(lanes.map(l=>'setblock '+pos(l.to)+' '+barrel));
    }else{
        // Reuse the saved connection and destination. The first batch must still be there before refilling.
        await check(0);
        await batch(lanes.map(({id,from})=>'data modify block '+pos(from)+' Items set value '+input(id,n)));
    }
    await check(n);
    await waitTicks(25);
    await check(n);
    const reloadedChunks=n?0:await reloadInventoryChunks(batch,until,true);
    if(!n)await check(n);
    if(baseline)return {reopened:!!n,reloadedChunks,blockedTicks,...review};
    const {errors,hopperTransfers,joinedMachineTicks}=nums(await batch('regionforge status'));
    assert.deepEqual([errors,hopperTransfers,joinedMachineTicks],[0,0,0]);
    return {reopened:!!n,reloadedChunks,blockedTicks,...review,errors,hopperTransfers,joinedMachineTicks};
}

// Read the actual saved block states and all item slots after each clean shutdown.
function audit(save,n){
    const chunks=new Map();
    function at(p,id){
        const [x,y,z]=p,key=[x>>4,z>>4].join(',');
        if(!chunks.has(key))chunks.set(key,save.read('','region',x>>4,z>>4));
        const chunk=chunks.get(key),state=savedBlock(chunk,x,y,z);
        assert.equal(state.Name,id,pos(p));
        const found=chunk.block_entities.filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(found.length,1,pos(p));
        assert.equal(found[0].id,id,pos(p));
        if(id===pipeId)for(const k of ['has_data','east','west'])assert.equal(state.Properties[k],'true');
        return found[0];
    }
    const inventories=lanes.map(({id,from,pipe,to})=>{
        assert.deepEqual(at(from,'minecraft:barrel').Items,[]);
        const link=at(pipe,pipeId);
        assert.deepEqual(link.ExtractingSides,[0,0,0,0,1,0]);
        assert.deepEqual(link.DisconnectedSides,[0,0,0,0,0,0]);
        assert.deepEqual(link.Upgrades,[]);
        const {Size,Items}=at(to,barrel).storageWrapper.contents.inventory;
        assert.equal(Size,27);
        verifyItems(id,n,Items);
        return {id,items:Items.slice().sort((a,b)=>a.Slot-b.Slot)};
    });
    for(const chunk of save.entityChunks())for(const e of chunk.Entities)
        if(e.id==='minecraft:item')assert.ok(!e.Item?.tag?.route&&!['farmersdelight:rice','minecraft:paper'].includes(e.Item?.id));
    assert.equal(chunks.size,8);
    const count=inventories.flatMap(l=>l.items).reduce((sum,s)=>sum+s.Count,0);
    assert.equal(count,36*(n+1));
    return {count,chunks:chunks.size,inventories};
}

function check(root,baseline){
    checkInventoryPack(root,baseline);
    const stat=fs.lstatSync(path.join(root,'server.properties'));
    assert.ok(stat.isFile()&&stat.nlink===1);
    const logs=path.join(root,'test-results');
    if(fs.existsSync(logs))assert.ok(fs.lstatSync(logs).isDirectory());
}
async function main([folder,profile,mode='strict',...rest]){
    assert.equal(rest.length,0);
    if(folder==='compare'){
        compare(...[profile,mode].map(f=>JSON.parse(fs.readFileSync(f,'utf8'))));
        console.log('PASS Pipez baseline and strict storage contents match on both boots');
        return;
    }
    assert.ok(['strict','baseline'].includes(mode));
    const baseline=mode==='baseline';
    assert.ok(folder&&/^[a-z0-9-]{1,30}$/.test(profile??''));
    const root=fs.realpathSync(folder);
    check(root,baseline);
    for(const suffix of ['.log','-1.log','.json'])
        assert.ok(!fs.existsSync(path.join(root,'test-results','rf-pipetransfer-'+profile+suffix)),'Use a fresh profile');
    const props=path.join(root,'server.properties'),original=fs.readFileSync(props);
    try{
        const {session,save,results}=lab(root,profile,mode,'pipetransfer');
        for(let n=0;n<2;n++){
            await session(context=>exercise(context,baseline));
            check(root,baseline);
            results.runs[n].audit=audit(openTestSave(root,results.world),n);
        }
        save();
    }finally{
        const st=fs.lstatSync(props);
        assert.ok(st.isFile()&&st.nlink===1);
        fs.writeFileSync(props,original);
    }
}
if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url))await main(process.argv.slice(2));

// Two boots of a strict, locked mixed-mod test fixture. The second boot only reads.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {cells} from './forge-logistics.mjs';
import {checkInventoryPack,inventoryPolicy,reloadInventoryChunks} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';

const [folder,profile,...rest]=process.argv.slice(2);
assert.ok(folder&&!rest.length&&/^[a-z0-9-]{1,30}$/.test(profile??''));
const root=fs.realpathSync(folder);
const blocks=['sophisticatedstorage:barrel','mekanism:basic_bin','ae2:sky_stone_chest',
    'refinedstorage:interface','create:item_vault','farmersdelight:wooden_basket'];
const samples=cells.flatMap(({x,z,id})=>blocks.flatMap((block,i)=>[false,true].map(changed=>({
    block,lane:id,changed,pos:[x+(changed?11:2),80,z+2+2*i].join(' '),
    key:block+' lane='+id+' changed='+changed,count:7+id+(changed?1:3)
}))));
const total=samples.reduce((n,s)=>n+s.count,0),status='regionforge status',time='time query gametime';
const tick=out=>Number(out.match(/The time is (\d+)/)?.[1]);
async function exercise({batch,until,text,n}){
    const review=await inventoryPolicy(batch);
    if(!n)await batch(cells.map(({x,z})=>'forceload add '+x+' '+z));
    await until(cells.map(({x,z,id})=>'execute if loaded '+x+' 80 '+z+' run say RF_STORAGE_READY_'+id),
        out=>cells.every(c=>out.includes('[Server] RF_STORAGE_READY_'+c.id)));
    if(!n)assert.doesNotMatch(await batch(samples.map(s=>'setblock '+s.pos+' '+s.block)),/Unknown block type/);
    const placed=await batch(samples.map((s,i)=>'execute if block '+s.pos+' '+s.block+' run say RF_PLACED_'+i+'_OK'));
    for(const [i,s] of samples.entries())assert.ok(placed.includes('[Server] RF_PLACED_'+i+'_OK'),s.key);
    // Give the modded blocks time to link or reconstruct their own inventories.
    const start=tick(await batch(time));
    await until(time,s=>tick(s)-start>=12);
    if(!n){
        await batch('rfmodinventory start');
        await until(status,out=>nums(out).blockJobs===0&&(text().match(/RF_STORAGE_RESULT /g)??[]).length>=samples.length,20000);
    }
    const answers=text().split(/\r?\n/).filter(s=>s.includes('RF_STORAGE_RESULT block='))
        .map(s=>s.slice(s.indexOf('RF_STORAGE_RESULT block=')+'RF_STORAGE_RESULT block='.length));
    assert.deepEqual(answers.sort(),n?[]:samples.map(s=>s.key+' outcome='+(s.changed?'STALE':'COMMITTED')+
        ' owner=true error=null').sort());
    const inventory=readInventory(await batch('rfmodinventory verify'));
    const reloadedChunks=n?0:await reloadInventoryChunks(batch,until,false);
    if(!n)assert.deepEqual(readInventory(await batch('rfmodinventory verify')),inventory);
    const counters=nums(await batch(status));
    const {blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors,joinedMachineTicks,hopperTransfers}=counters;
    assert.deepEqual([blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors,joinedMachineTicks,hopperTransfers],
        [0,n?0:samples.length/2,n?0:samples.length/2,0,0,0,0,0]);
    return {reopened:!!n,reloadedChunks,...review,answers,inventory,total,blockJobCommits,blockJobRetired,errors};
}
function readInventory(out){
    assert.equal(nums(out).items,total);
    const observed=out.split(/\r?\n/).filter(s=>s.includes('RF_STORAGE_CHECK block='));
    assert.equal(observed.length,samples.length);
    return samples.map(({key,count})=>{
        const lines=observed.filter(s=>s.includes('RF_STORAGE_CHECK block='+key+' count='));
        assert.equal(lines.length,1,key);
        const row=nums(lines[0]);
        assert.equal(row.count,count,key);
        assert.ok(row.slots>=1&&row.slots<=256,key);
        return {key,count,slots:row.slots};
    });
}

checkInventoryPack(root);
const props=path.join(root,'server.properties');
function regular(){const st=fs.lstatSync(props);assert.ok(st.isFile()&&st.nlink===1)}
regular();
const original=fs.readFileSync(props);
try{
    const {session,save,results}=lab(root,profile,'strict','modinventory');
    for(let i=0;i<2;i++){
        checkInventoryPack(root);
        await session(exercise);
    }
    checkInventoryPack(root);
    assert.deepEqual(results.runs[0].inventory,results.runs[1].inventory);
    save();
}finally{
    regular();
    fs.writeFileSync(props,original);
}

// node test/integration/inventory-remainder.mjs .work/v2-inventory <fresh profile>
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {cells} from './forge-logistics.mjs';
import {checkInventoryPack,inventoryPolicy,reloadInventoryChunks} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';

const [folder,profile,...rest]=process.argv.slice(2);
assert.ok(folder&&!rest.length&&/^[a-z0-9-]{1,30}$/.test(profile??''));
const root=fs.realpathSync(folder),status='regionforge status';
const routedBlock='sophisticatedstorage:barrel';
const blocks=['farmersdelight:wooden_basket','ae2:sky_stone_chest','create:item_vault',routedBlock];
const samples=cells.flatMap(({x,z,id})=>blocks.map((block,i)=>({
    block,key:'block='+block+' lane='+id,pos:[x+4,80,z+3+3*i].join(' ')
})));
const rows=(out,marker)=>out.split(/\r?\n/).filter(line=>line.includes(marker))
    .map(line=>line.slice(line.indexOf(marker)+marker.length)).sort();
const expected=suffix=>samples.map(s=>s.key+suffix).sort();

async function exercise({batch,until,text,n}){
    const review=await inventoryPolicy(batch);
    if(!n)await batch(cells.map(({x,z})=>'forceload add '+x+' '+z));
    await until(cells.map(({x,z,id})=>'execute if loaded '+x+' 80 '+z+' run say RF_REMAINDER_READY_'+id),
        out=>cells.every(c=>out.includes('[Server] RF_REMAINDER_READY_'+c.id)));
    if(!n)await batch(samples.map(s=>'setblock '+s.pos+' '+s.block));
    const time='time query gametime',tick=out=>Number(out.match(/The time is (\d+)/)?.[1]);
    const start=tick(await batch(time));
    await until(time,out=>tick(out)-start>=12);
    if(!n){
        await batch('rfpartialinventory start');
        await until(status,out=>nums(out).blockJobs===0&&rows(text(),'RF_REMAINDER_JOB ').length>=samples.length,20000);
    }
    const jobs=rows(text(),'RF_REMAINDER_JOB '),inserts=rows(text(),'RF_REMAINDER_INSERT ');
    assert.deepEqual(jobs,n?[]:expected(' outcome=COMMITTED owner=true error=null'));
    // Every preview accepts two items into slot 0. The barrel routes the real excess into slot 1.
    assert.deepEqual(inserts,n?[]:samples.map(({key,block})=>key+(block===routedBlock
        ?' routed=true simulated=2 returned=0':' routed=false simulated=2 returned=2')).sort());
    const partial=inserts.filter(s=>nums(s).returned===2).length;
    const routed=inserts.filter(s=>nums(s).returned===0).length;
    assert.deepEqual([partial,routed],n?[0,0]:[12,4]);
    const verify=async()=>rows(await batch('rfpartialinventory verify'),'RF_REMAINDER_CHECK ');
    const inventory=await verify();
    assert.deepEqual(inventory,expected(' target=64 source=2'));
    const reloadedChunks=n?0:await reloadInventoryChunks(batch,until,false);
    if(!n)assert.deepEqual(await verify(),inventory);
    const {blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors,joinedMachineTicks,hopperTransfers}
        =nums(await batch(status));
    assert.deepEqual([blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors,joinedMachineTicks,hopperTransfers],
        [0,n?0:samples.length,0,0,0,0,0,0]);
    const total=inventory.map(nums).reduce((sum,s)=>sum+s.target+s.source,0);
    assert.equal(total,16*66);
    return {reopened:!!n,reloadedChunks,...review,jobs,inserts,partial,routed,inventory,total,blockJobCommits,errors};
}

checkInventoryPack(root);
const props=path.join(root,'server.properties'),logs=path.join(root,'test-results');
function regular(){const st=fs.lstatSync(props);assert.ok(st.isFile()&&st.nlink===1)}
regular();
if(fs.existsSync(logs))assert.ok(fs.lstatSync(logs).isDirectory());
for(const suffix of ['.log','-1.log','.json'])
    assert.ok(!fs.existsSync(path.join(logs,'rf-inventoryremainder-'+profile+suffix)),'Use a fresh profile');
const original=fs.readFileSync(props);
try{
    const {session,save,results}=lab(root,profile,'strict','inventoryremainder');
    for(let n=0;n<2;n++){
        await session(exercise);
        checkInventoryPack(root);
    }
    assert.deepEqual(results.runs[0].inventory,results.runs[1].inventory);
    save();
}finally{
    regular();
    fs.writeFileSync(props,original);
}

// node test/integration/inventory-plan.mjs <v2-api or v2-inventory> <fresh profile> [--industrial]
// Strict guard on both boots. Only the explicit immutable planning job may run off-owner.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {openTestSave} from './anvil.mjs';
import {planningFixture} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';

const {root,profile,mode,verifyFiles,review}=planningFixture(process.argv.slice(2));
const cells=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
const samples=['APPLY','COUNT','TAG','CAPABILITY','REPLACE','CANCEL','TAG_IN_PLACE','CAP_DATA','RACE'];
const jobCount=cells.length*(samples.length+1); // RACE submits two identical snapshots.
const commitCount=cells.length*2;
const status='regionforge status';
const time='time query gametime';
const tick=raw=>Number(raw.match(/The time is (\d+)/)?.[1]);
const expectedResult=sample=>sample==='CANCEL'?'CANCELLED':sample==='APPLY'?'COMMITTED':'STALE';

function inspect(log,n){
    const results=[...log.matchAll(/RF_PLAN_RESULT lane=(\d+) sample=(\w+) attempt=(\d+) outcome=(\w+) owner=(\w+)/g)];
    const commits=[...log.matchAll(/RF_PLAN_COMMIT lane=(\d+) sample=(\w+) attempt=(\d+) action=(\w+) slot=(\d+) steps=(\d+)/g)];
    assert.equal((log.match(/RF_PLAN_RESULT/g)||[]).length,n?0:jobCount);
    assert.equal((log.match(/RF_PLAN_COMMIT/g)||[]).length,n?0:commitCount);
    assert.equal(results.length,n?0:jobCount);
    assert.equal(commits.length,n?0:commitCount);
    const jobs=[];
    if(!n)for(const lane of cells.keys())for(const sample of samples){
        const expected=sample==='RACE'?['COMMITTED','STALE']:[expectedResult(sample)];
        const outcomes=[];
        for(let attempt=0;attempt<expected.length;attempt++){
            const match=([,index,name,id])=>+index===lane&&name===sample&&+id===attempt;
            const matches=results.filter(match);
            assert.equal(matches.length,1);
            const [outcome,owner]=matches[0].slice(4);
            assert.equal(owner,'true');
            outcomes.push(outcome);
            const action=outcome==='COMMITTED'?'SWAP':null;
            assert.deepEqual(commits.filter(match).map(r=>r.slice(4)),action?[[action,String(4+5*lane),'27']]:[]);
            jobs.push({lane,sample,attempt,outcome,action});
        }
        assert.deepEqual(outcomes.sort(),expected,'lane '+lane+' '+sample);
    }
    return jobs;
}

async function exercise({n,batch,until,text}){
    if(!n)await batch(cells.map(([x,z])=>'forceload add '+x+' '+z));
    await until(cells.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_PLAN_READY_'+i),
        out=>cells.every((_,i)=>out.includes('RF_PLAN_READY_'+i)));
    const initial=await batch([status,'regionforge compat']);
    const policy=await review(batch,initial);
    assert.match(initial,/\bmachines=false\b/);
    if(!n){
        await batch('rfinventoryplan start');
        await until(status,s=>nums(s).blockJobs===0&&(text().match(/RF_PLAN_RESULT/g)||[]).length>=jobCount,20000);
    }
    const start=tick(await batch(time));
    await until(time,out=>tick(out)-start>=10);
    const {blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors}=nums(await batch(status));
    assert.deepEqual([blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors],
        [0,n?0:commitCount,n?0:jobCount-commitCount,0,0,0]);
    const jobs=inspect(text(),n);
    const verified=nums(await batch('rfinventoryplan verify')).capabilities;
    assert.equal(verified,cells.length*samples.length*3);
    return {reopened:!!n,blockJobCommits,blockJobRetired,verified,jobs,...policy};
}

// A successful plan swaps the largest emerald stack with slot zero, ignoring the larger diamond stack.
// Verify every slot, including nested ordinary NBT and the independently mutated Forge capability.
function audit(world){
    const save=openTestSave(root,world);
    const layouts=[];
    for(const [lane,[x,z]] of cells.entries()){
        const chunk=save.read('','region',x>>4,z>>4);
        const drops=save.read('','entities',x>>4,z>>4)?.Entities??[];
        const cargo=['minecraft:emerald','minecraft:diamond','minecraft:prismarine_crystals','minecraft:paper'];
        assert.ok(!drops.some(e=>e.id==='minecraft:item'&&cargo.includes(e.Item?.id)));
        for(const [index,sample] of samples.entries()){
            const found=chunk.block_entities.filter(b=>b.x===x+2+index%6*2&&b.y===79&&b.z===z+4+Math.floor(index/6)*2);
            assert.equal(found.length,1);
            assert.equal(found[0].id,'minecraft:barrel');
            const emerald=(Slot,Count,revision)=>({Slot,id:'minecraft:emerald',Count,tag:{route:{lane,revision}}});
            const crystals=(Slot,Count,papers)=>({Slot,id:'minecraft:prismarine_crystals',Count,
                ForgeCaps:{'regionforgeprobe:plan':{Size:1,Items:[{Slot:0,id:'minecraft:paper',Count:papers}]}}});
            const swap=sample==='APPLY'||sample==='RACE',small=3+lane+(sample==='COUNT'?1:0),large=14+lane;
            const revision=sample==='TAG'?2:sample==='TAG_IN_PLACE'?3:1;
            const items=found[0].Items.slice().sort((a,b)=>a.Slot-b.Slot);
            assert.deepEqual(items,[emerald(0,swap?large:small,1),{Slot:1,id:'minecraft:diamond',Count:64},
                emerald(2,1,7),emerald(4+5*lane,swap?small:large,revision),
                crystals(24,3,1),crystals(25,6,1),crystals(26,8,sample==='CAP_DATA'?3:2)],'lane '+lane+' '+sample);
            layouts.push({lane,sample,items});
        }
    }
    assert.equal(layouts.length,cells.length*samples.length);
    return layouts;
}

verifyFiles();
const props=path.join(root,'server.properties');
const regular=()=>{const st=fs.lstatSync(props);assert.ok(st.isFile()&&st.nlink===1)};
regular();
const original=fs.readFileSync(props);
try{
    const {session,save,results}=lab(root,profile,mode,'inventoryplan');
    for(let n=0;n<2;n++){
        verifyFiles(results.sha256);
        await session(exercise);
        results.runs[n].barrels=audit(results.world);
    }
    verifyFiles(results.sha256);
    assert.deepEqual(results.runs[1].barrels,results.runs[0].barrels);
    save();
}finally{
    regular();
    fs.writeFileSync(props,original);
}

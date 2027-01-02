// Real Forge inventory transfers, exclusive to a fresh rf-inventory-* world.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {lab,nums} from './lab.mjs';
import {preflight} from './test-policy.mjs';
import {checkFixture} from './forge-matrix.mjs';

const [dir,profile,mode,...extra]=process.argv.slice(2);
const fixtures={probe:'v2-probe',guard:'v2-api',immediate:'v2-immediate'};
assert.ok(!extra.length&&Object.hasOwn(fixtures,mode)&&/^[a-z0-9-]{1,30}$/.test(profile||''));
const core='regionforge-1.20.1-0.5.9.jar',probe='regionforgeprobe.jar';
const expected=Object.fromEntries([core,probe].map(jar=>[jar,crypto.createHash('sha256')
    .update(fs.readFileSync(new URL('../../build/'+jar,import.meta.url))).digest('hex')]));
function check() {
    preflight(dir);
    assert.deepEqual(checkFixture(dir,fixtures[mode],core,probe),expected);
}
check();
const {session,save,results}=lab(dir,profile,mode,'inventory');
assert.deepEqual(results.sha256,expected);
const cells=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
const ready=cells.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_INV_READY_'+i);
const finished={source:0,moving:0,output:1152,caps:1152,sideSource:4,sideMoving:0,sideOutput:16};

async function measure({n,batch,until}){
    if(!n)await batch(cells.map(([x,z])=>'forceload add '+x+' '+z));
    await until(ready,s=>cells.every((_,i)=>s.includes('RF_INV_READY_'+i)));
    if(!n)await batch('rfinventory build');
    const raw=await until('rfinventory report',s=>{
        const row=nums(s);
        // Also capture stalled/invalid transfers after more than two full transfer windows.
        return n||row.output===finished.output&&row.sideOutput===finished.sideOutput||row.audits>=160;
    },20000);
    const proof=raw.split(/\r?\n/).find(line=>line.startsWith('RF_INVENTORY_RESULT '));
    assert.ok(proof,'No inventory probe report');
    console.log('boot',n,proof);
    const status=await batch('regionforge status');
    const {errors,hopperTicks,hopperTransfers,hopperPeak,hopperOwnerCalls,machineTicks}=nums(status);
    const field=key=>status.match(new RegExp('\\b'+key+'=([\\w-]+)(?=\\s|$)'))?.[1];
    return {reopened:n===1,...nums(proof),errors,hopperTicks,hopperTransfers,hopperPeak,hopperOwnerCalls,machineTicks,
        machines:field('machines'),ownerBatching:field('ownerBatching'),liveGuard:field('liveGuard')};
}

await session(measure);
check();
await session(measure);
check();
// Retain both boots for comparison on an unfixed build. A failing run must not print PASS.
fs.writeFileSync(path.join(dir,'test-results',results.world+'-observed.json'),JSON.stringify(results,null,2)+'\n',{flag:'wx'});
const [first,reopened]=results.runs;
for(const row of results.runs) {
    assert.equal(row.machines,'false','a mod can replace a ticker even on a vanilla block entity');
    assert.equal(row.hopperTicks+row.hopperTransfers+row.machineTicks,0);
    assert.equal(row.ownerBatching,String(mode!=='immediate'));
    assert.equal(row.liveGuard,mode==='guard'?'unreviewed-mods':'open');
    for(const [key,value] of Object.entries(finished))assert.equal(row[key],value,key);
    for(const key of ['invalid','tagged','simulationErrors','sideWrong','errors','wrong','region','cooldownWrong'])
        assert.equal(row[key],0,key);
}
assert.ok(first.audits>=8);
assert.ok(first.cooldowns>=144*6,'no cooldown callbacks observed');
for(const key of ['copies','loads','saves'])assert.ok(first[key]>0,key);
for(const key of ['simExtract','simInsert','rejectedExtract','rejectedInsert'])assert.ok(first[key]>=16,key);
for(const key of ['committedExtract','committedInsert']){
    assert.equal(first[key],16,key);
    assert.equal(reopened[key],0,key+' replayed');
}
assert.ok(reopened.restored>=144,'Missing deserialized item capabilities');
save();

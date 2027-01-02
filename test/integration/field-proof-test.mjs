// Pair the public rows with the intended terrain, controls and build. The
// data-level tests exercise the independent timing and storage invariants.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {readTrial} from './travel-proof.mjs';
import {profiles,context,verifyProfile,verifyField,tps,atSave,stability} from '../../tools/field-model.mjs';

const [folder]=process.argv.slice(2);
let data;
if(folder){
    const records=profiles.map(({label})=>fs.existsSync(path.join(folder,label+'-audit.json'))?readTrial(folder,label):null);
    data={...context,trials:records};
}else data=JSON.parse(fs.readFileSync('docs/results/v0.5.9/travel.json','utf8'));
const full=data.trials.every(Boolean);
if(full)verifyField(data);
else assert.ok(folder&&data.trials.filter(Boolean).length>=28);
const rows=data.trials.map((t,i)=>{if(t)verifyProfile(t,profiles[i]);return t});
const lookup=label=>rows[profiles.findIndex(p=>p.label===label)];
const source=lookup('prep60-world-6-io-long');
assert.ok(source&&tps(source)>0&&tps(source)<=20);
assert.equal(atSave(source,source.firstTick),undefined);
assert.equal(atSave(source,source.intervals[0][0]),source.intervals[0]);
assert.equal(atSave(source,source.intervals[0][0]+1),source.intervals[1]);
let rejected=0;
function reject(f){
    assert.throws(f,assert.AssertionError);
    rejected++;
}
for(const [i,t] of rows.entries()){
    if(!t)continue;
    const item=profiles[i];
    reject(()=>verifyProfile({...t,core:'0'.repeat(64)},item));
    reject(()=>verifyProfile({...t,core:t.core},profiles.find(p=>p.build!==item.build)));
}
const swap=(a,b)=>reject(()=>verifyProfile(lookup(a),profiles.find(p=>p.label===b)));
swap('prep60-world-4-io-long','prep60-world-6-io-long');
swap('prep60-world-4-serial-a','prep60-world-4-io-b');
swap('cold60-nohold-a','cold60-final-two');
swap('cold60-normal-a','cold60-final-three');
swap('prep60-final-now','cold60-final-one');
swap('prep60-world-4-off-a','prep60-world-4-b');
if(full){
    const input=['prep60-world-4-mid-r','prep60-world-6-mid-j','prep60-world-6-mid-r'].map(lookup);
    assert.deepEqual(input.map(stability),[
        {slow:0,otherSlow:0,verySlow:0,overBudget:0,longest:0,otherMax:136.31},
        {slow:4,otherSlow:3,verySlow:1,overBudget:5,longest:3,otherMax:128.72},
        {slow:59,otherSlow:57,verySlow:45,overBudget:69,longest:43,otherMax:129.94}
    ]);
    const limit=structuredClone(input[0]);
    for(const row of limit.intervals){row[2]=19;row[4]=50}
    assert.deepEqual(stability(limit),{slow:0,otherSlow:0,verySlow:0,overBudget:0,longest:0,otherMax:136.31});
    for(const row of limit.intervals.slice(-4))row[2]=18;
    assert.equal(stability(limit).longest,4);
    assert.equal(stability(limit).verySlow,0);
    assert.throws(()=>stability({intervals:[]}),assert.AssertionError);
    const unused=structuredClone(data);
    for(const [i,t] of unused.trials.entries())if(profiles[i].build==='j'&&t.experiment.view===6){
        const p=t.storage.autosave;
        p.lateWrites+=p.middleWrites;
        p.middleWrites=0;
        verifyProfile(t,profiles[i]);
    }
    reject(()=>verifyField(unused));
    for(const edit of [
        x=>x.workers--,x=>x.spacing++,x=>x.logicalProcessors--,x=>x.syncChunkWrites=false,
        x=>x.plugins++,x=>x.otherMods++,x=>x.normalSeed--,x=>x.columns.reverse(),
        x=>x.profiles.splice(2,1),x=>x.profiles[0].label='other',x=>x.trials.pop(),
        x=>x.trials.reverse(),x=>x.trials[2]=x.trials[1],x=>x.trials[0].notes='unexpected'
    ]){
        const changed=structuredClone(data);
        edit(changed);
        reject(()=>verifyField(changed));
    }
}
console.log('PASS',rows.filter(Boolean).length,'fixed profiles,',rejected,'mislabelled or altered comparisons rejected');

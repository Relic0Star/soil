// Cross-check the 0.5.9 controls and the separate normal-world setup interval.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {readTrial,validate,summarize} from './travel-proof.mjs';

const [folder]=process.argv.slice(2);
const trials=folder?['cold60-final-one','cold60-nohold-a','cold60-normal-a','prep60-final-now','prep8-world-4-one','prep60-world-4-off-a']
    .map(label=>readTrial(folder,label)):
    JSON.parse(fs.readFileSync('docs/results/v0.5.9/travel.json','utf8')).trials.filter(t=>Object.hasOwn(t,'experiment'));
for(const t of trials){validate(t);assert.ok(t.experiment)}
const active=trials.find(t=>t.route==='cold'&&t.experiment.arrivals.accepted>0&&t.experiment.uniformWrites);
const prepared=trials.find(t=>t.experiment.terrain==='normal'&&t.mode==='auto');
assert.ok(active&&prepared);
assert.equal(active.experiment.arrivals.accepted,15);
assert.ok(trials.some(t=>t.route==='cold'&&t.mode==='auto'&&!t.experiment.holds&&t.experiment.arrivals.accepted===0));
assert.ok(trials.some(t=>t.route==='cold'&&t.mode==='auto'&&!t.experiment.uniformWrites&&t.experiment.packing.uniform===0));
assert.deepEqual(prepared.stages.map(s=>s.name),['ready','platforms','arrived','settled','released','steady']);
let bad=0;
function reject(t,edits){
    for(const edit of edits){
        const changed=structuredClone(t);
        edit(changed.experiment,changed);
        assert.throws(()=>validate(changed),assert.AssertionError,'invalid control '+bad);
        bad++;
    }
}
reject(active,[
    e=>e.holds=false,
    e=>e.setupEntityPeak=1,
    e=>e.uniformWrites=false,
    e=>e.arrivals.accepted--,
    e=>e.arrivals.held++,
    e=>e.arrivals.bursts++,
    e=>e.arrivals.candidates++,
    e=>e.arrivals.failed++,
    e=>e.arrivals.releaseErrors++,
    e=>e.arrivals.released--,
    e=>e.arrivals.holdTicks++,
    e=>e.arrivals.limit++,
    e=>e.arrivals.unknown=1,
    e=>e.packing.uniform=0,
    e=>e.packing.mixed=0,
    e=>e.packing.other=0,
    e=>e.disconnect.elapsedMs=46000,
    e=>e.disconnect.polls=0,
    e=>e.disconnect.remaining=61,
    e=>e.disconnect.remaining=1,
    e=>e.terrain='normal',
    e=>e.view=6,
    e=>e.floor=300,
    e=>e.identifier='unexpected'
]);
reject(prepared,[
    e=>e.terrain='flat',
    e=>e.view=5,
    e=>e.floor--,
    e=>e.arrivals.accepted++,
    (e,t)=>t.stages.splice(1,1),
    (e,t)=>t.stages[1].name='arrived'
]);
const stopped=trials.find(t=>t.mode==='off'&&t.experiment.terrain==='normal');
assert.ok(stopped);
reject(stopped,[
    e=>e.setupEntityPeak++,
    (e,t)=>t.entityPeak++,
    (e,t)=>t.intervals[0][12]=0.2
]);
if(folder){
    const passive=JSON.parse(fs.readFileSync(path.join(folder,'prep60-world-4-off-a.json'),'utf8'));
    for(const edit of [
        r=>r.rows[1].entityPeak++,
        r=>r.rows[1].hopperPeak++,
        r=>r.rows[2].cpu.regionCores=0.2,
        r=>r.phases.find(p=>p.stage==='spread').entityPeak++
    ]){
        const changed=structuredClone(passive);
        edit(changed);
        assert.throws(()=>summarize(changed,stopped.audit,stopped.receipt),assert.AssertionError);
        bad++;
    }
    const r=JSON.parse(fs.readFileSync(path.join(folder,'prep8-world-4-one.json'),'utf8'));
    for(const edit of [
        x=>delete x.stats.arrivals,x=>delete x.stats.disconnect,x=>delete x.stats.packing,
        x=>delete x.terrain,x=>x.floor--,x=>x.view=6,x=>x.terrain='unknown'
    ]){
        const changed=structuredClone(r);
        edit(changed);
        assert.throws(()=>summarize(changed,prepared.audit,prepared.receipt),assert.AssertionError);
        bad++;
    }
}
console.log('PASS',trials.length,'arrival and terrain trials,',bad,'alterations rejected');

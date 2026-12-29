// Check the released summaries offline. A private run can be checked before
// collection by supplying the parent and its fresh profile prefix.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {cases} from './cases.mjs';
import {checkStorageCase} from '../../tools/storage-cases.mjs';
import {storageProof} from '../../tools/report-model.mjs';

const [root,tag,...extra]=process.argv.slice(2);
assert.ok(!extra.length&&Boolean(root)===Boolean(tag));
const selected=cases(tag).filter(t=>['packing','arrivals','tick-index','autosave'].includes(t.script));
const samples={};
let rejected=0;
for(const t of selected){
    const source=root?path.join(root,t.fixture,'test-results',t.file+'.json'):'docs/results/v0.5.9/'+t.id+'.json';
    const sample=samples[t.id]=JSON.parse(fs.readFileSync(source,'utf8'));
    const verify=r=>checkStorageCase(t.script,t.mode,r);
    verify(sample);
    function reject(...edits){
        for(const edit of edits){
            const altered=structuredClone(sample);
            edit(altered,altered.runs[0],altered.runs[1]);
            assert.throws(()=>verify(altered),assert.AssertionError,'accepted '+t.id+' edit '+rejected);
            rejected++;
        }
    }
    reject(r=>r.mode='wrong',r=>r.mods.push('extra.jar'),r=>r.runs.pop(),
        r=>r.world+='-clone',r=>r.profile+='-clone',r=>r.sha256['other.jar']='f'.repeat(64));
    if(t.mode==='guard')reject(r=>r.mods[1]='other.jar');
    if(t.mode==='disabled')reject(r=>r.policy=[],r=>r.policy.push(...r.policy));
    switch(t.script){
        case 'packing':
            reject((_,x)=>x.verified--,(_,x,y)=>y.disk.sections--,(_,x)=>x.disk.sha256='f'.repeat(64));
            if(t.mode!=='baseline'){
                const uniform=t.mode==='auto'||t.mode==='uniform',mixed=t.mode==='auto'||t.mode==='mixed';
                reject((_,x)=>x.counters.uniform=uniform?0:1,(_,x)=>x.counters.mixed=uniform?1:2,
                    (_,x)=>x.counters.converted=mixed?0:1,(_,x,y)=>y.counters.compacted=mixed?0:1,
                    (_,x)=>delete x.counters.compacted);
            }
            if(t.mode==='uniform'||t.mode==='mixed')reject(r=>r.policy=[],r=>r.policy.push('mixed-section-writes=false'));
            break;
        case 'arrivals':
            reject((_,x)=>x.safe.held++,(_,x)=>x.prepared.accepted++,(_,x,y)=>y.fresh.held++,(_,x)=>x.stopping.releaseErrors++);
            break;
        case 'tick-index':
            reject((_,x)=>x.mismatches++,(_,x)=>x.indexProbes++,(_,x,y)=>y.updates--,(_,x)=>x.indexMarks=x.indexEdits+1);
            break;
        case 'autosave':
            reject((_,x)=>x.frame.savePeak=4,(_,x,y)=>y.paused=false,(_,x)=>x.after.saveErrors++,
                (_,x)=>x.after.saveChecks++,(_,x,y)=>y.disk.emeralds--,(_,x)=>x.frame.saveScans++);
            break;
    }
}
assert.equal(selected.length,15);
const rows=storageProof(samples);
assert.equal(new Set(rows.map(row=>row[0])).size,4);
assert.ok(rows.every(row=>row.length===3&&row.every(s=>typeof s==='string'&&s.length&&!/undefined|NaN/.test(s))));
console.log('PASS',selected.length,'local storage cases and',rejected,'altered records rejected');

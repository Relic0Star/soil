// Re-run the published normal-terrain controls. When the private receipts
// are available, bind each independent Anvil scan to exactly one raw run.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {readTrial,summarize,validate} from './travel-proof.mjs';
import {parallelWriting,storageControls,verifyStorage} from './storage-proof.mjs';

const [folder]=process.argv.slice(2);
const files=folder?fs.readdirSync(folder).filter(f=>f.endsWith('.region-proof')):[];
const trials=folder?files.map(n=>readTrial(folder,n.slice(0,-13))):
    JSON.parse(fs.readFileSync('docs/results/v0.5.9/travel.json','utf8')).trials.filter(t=>t.storage);
for(const t of trials){validate(t);assert.ok(t.storage)}
const serial=trials.find(t=>!t.storage.parallel&&t.mode==='auto');
const indexed=trials.find(t=>t.storage.lookup);
const paced=trials.find(t=>t.storage.paced&&t.windows===120);
const edits=trials.find(t=>t.storage.tickIndex?.indexMarks&&t.windows===120);
const early=trials.find(t=>t.storage.autosave?.middleWrites&&t.storage.autosave.lateWrites&&t.windows===120);
assert.ok(serial&&indexed&&indexed.storage.parallel);
// Replay a local serial fallback without lowering the E5 comparison's
// requirement that all measured rows use exactly eight workers.
{
    const label='prep8-world-4-local',mode='auto',receipt=serial.receipt;
    const raw={label,mode,terrain:'normal',rows:[{workers:1}],stats:{writing:serial.storage.writing}};
    const scan={label,...serial.storage.regions};
    const controls=storageControls(raw,receipt,scan);
    assert.equal(controls.storage.parallel,false);
    verifyStorage({...serial,...controls});
    assert.equal(parallelWriting(mode,label,2),true);
    assert.equal(parallelWriting(mode,'prep8-world-4-serial-a',8),false);
    assert.equal(parallelWriting('off',label,8),false);
    for(const n of [0,33,1.5,undefined])assert.throws(()=>parallelWriting(mode,label,n),assert.AssertionError);
}
if(!folder)assert.ok(paced&&edits&&early,'missing paced, edit or mid-cycle long trial');
let bad=0;
function reject(t,edits){
    for(const edit of edits){
        const changed=structuredClone(t);
        edit(changed.storage,changed);
        assert.throws(()=>validate(changed),assert.AssertionError,'accepted invalid storage control '+bad);
        bad++;
    }
}
reject(indexed,[
    s=>s.parallel=false,s=>s.writing.writeErrors++,s=>s.writing.writeInline++,
    s=>s.writing.writePeak=1,s=>s.writing.writePeak=5,s=>s.writing.writeBatches=0,
    s=>s.writing.chunksWritten=s.writing.writeBatches*32+1,s=>s.writing.chunksWritten=1,
    s=>s.writing.extra=1,s=>s.regions.receipt='1'.repeat(64),s=>s.regions.watchdog=true,
    s=>s.regions.chunks++,s=>s.regions.full=0,s=>s.regions.full=s.regions.chunks+1,
    s=>s.regions.biomes--,s=>s.regions.sections++,s=>s.regions.regions=0,s=>s.regions.blockEntities=0,
    s=>s.regions.digest='bad',s=>s.regions.log='unexpected',s=>s.lookup=false,
    s=>s.tickIndex.indexHits=0,s=>s.tickIndex.indexPages=0,s=>s.tickIndex.indexProbes--,
    s=>s.tickIndex.mismatches++,s=>s.tickIndex.indexMisses=-1,s=>s.tickIndex.note='extra',
    s=>delete s.tickIndex,s=>delete s.lookup,s=>delete s.writing,s=>delete s.regions
]);
reject(serial,[s=>s.parallel=true,s=>s.writing.writeBatches++,s=>s.writing.chunksWritten++,s=>s.writing.writePeak++]);
if(paced)reject(paced,[
    s=>s.autosave.savePeak=4,s=>s.autosave.saveErrors++,s=>s.paced=false,s=>s.autosave.saveScans=0,
    s=>s.autosave.saveChecks=0,s=>s.autosave.saveWrites=0,s=>s.autosave.savePending=65537,
    s=>s.autosave.saveTick=1,s=>s.autosave.saveYields=-1,s=>s.autosave.saveExpired=-1,
    s=>s.tickIndex.indexBlocks=0,s=>s.tickIndex.indexFluids=0,s=>delete s.autosave,s=>delete s.paced
]);
if(early)reject(early,[
    s=>s.autosave.middleScans=0,s=>s.autosave.middleWrites=s.autosave.saveWrites+1,
    s=>s.autosave.lateWrites=s.autosave.saveWrites,s=>s.autosave.steadyPeak=3,
    s=>delete s.autosave.steadyPeak
]);
// A clean snapshot still has a real scan. Native saves may have already
// written all of the chunks before the paced pass gets to them.
if(early){
    const idle=structuredClone(early),p=idle.storage.autosave;
    Object.assign(p,{middleWrites:0,lateWrites:2,saveWrites:2,savePeak:1,steadyPeak:1});
    validate(idle);
    reject(idle,[s=>s.autosave.middleScans=0,s=>s.autosave.steadyPeak=0]);
    Object.assign(p,{lateWrites:0,saveWrites:0,savePeak:0,steadyPeak:0});
    validate(idle);
    reject(idle,[s=>s.autosave.saveChecks=0,s=>s.autosave.savePeak=1,s=>s.autosave.steadyPeak=1]);
}
if(edits)reject(edits,[
    s=>s.tickIndex.indexMarks=s.tickIndex.indexEdits+1,
    s=>s.tickIndex.indexEdits=0,s=>s.tickIndex.indexMarks=0,
    s=>delete s.tickIndex.indexEdits,s=>delete s.tickIndex.indexMarks
]);
if(folder){
    const name=files.find(n=>n.includes('6-index-a'));
    const read=n=>JSON.parse(fs.readFileSync(path.join(folder,n),'utf8'));
    const proof=read(name);
    const raw=read(proof.label+'.json');
    const trial=trials.find(t=>t.receipt===proof.receipt);
    assert.deepEqual(summarize(raw,trial.audit,trial.receipt,proof),trial);
    for(const edit of [p=>p.label+='x',p=>p.receipt='0'.repeat(64),p=>p.extra=1,p=>p.watchdog=true]){
        const changed=structuredClone(proof);
        edit(changed);
        assert.throws(()=>summarize(raw,trial.audit,trial.receipt,changed),assert.AssertionError);
        bad++;
    }
    assert.throws(()=>summarize(raw,trial.audit,trial.receipt),assert.AssertionError);
    bad++;
}
console.log('PASS',trials.length,'storage scans and',bad,'damaged or mismatched controls rejected');

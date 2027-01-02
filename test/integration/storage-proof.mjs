// Storage data is published only for normal-terrain runs with an independent
// post-stop scan. Old runs did not record these counters and are kept distinct.
import assert from 'node:assert/strict';

const fields=(o,names)=>{
    assert.ok(o&&typeof o==='object'&&!Array.isArray(o));
    assert.deepEqual(Object.keys(o).sort(),names.split(' ').sort());
};
const uint=(n,min=0,max=Number.MAX_SAFE_INTEGER)=>assert.ok(Number.isSafeInteger(n)&&n>=min&&n<=max);
const has=(o,k)=>Object.hasOwn(o,k);
const digest=v=>assert.ok(typeof v==='string'&&/^[a-f0-9]{64}$/.test(v));

// FlushGroup uses the submitting mailbox and at most workers - 1 helpers.
// A one-worker server correctly uses the original serial writer in auto mode.
export function parallelWriting(mode,label,workers){
    uint(workers,1,32);
    return mode==='auto'&&workers>1&&!label.includes('-serial-');
}

export function storageControls(r,receipt,scan){
    const {writing,tickIndex,autosave}=r.stats;
    if(!has(r.stats,'writing')){
        assert.ok(!has(r.stats,'tickIndex')&&!has(r.stats,'autosave')&&scan===undefined);
        return {};
    }
    assert.ok(scan&&r.terrain==='normal'&&scan.label===r.label&&scan.receipt===receipt);
    const {label,...regions}=scan;
    const on=r.mode==='auto';
    const s={parallel:parallelWriting(r.mode,label,r.rows[0].workers),writing,regions};
    if(has(r.stats,'tickIndex'))Object.assign(s,{lookup:on&&!label.includes('-noidx-'),tickIndex});
    if(has(r.stats,'autosave'))Object.assign(s,{paced:on&&!label.includes('-nopace-'),autosave});
    return {storage:s};
}

export function verifyStorage(t){
    const s=t.storage;
    assert.ok(s&&t.experiment?.terrain==='normal'&&t.coverage==='continuous');
    const indexed=has(s,'tickIndex'),pacing=has(s,'autosave');
    fields(s,'parallel writing regions'+(indexed?' lookup tickIndex':'')+(pacing?' paced autosave':''));
    const r=s.regions;
    fields(r,'receipt watchdog regions chunks full sections biomes blockEntities digest');
    digest(r.digest);
    assert.equal(r.receipt,t.receipt);
    assert.equal(r.watchdog,false);
    uint(r.chunks,1);
    uint(r.regions,1,r.chunks);
    uint(r.full,t.players/4,r.chunks);
    // This workload never visits a different dimension. All records have
    // 24 overworld sections, including the unfinished generation fringe.
    uint(r.sections);assert.equal(r.sections,24*r.chunks);
    assert.equal(r.biomes,r.sections);
    uint(r.blockEntities,t.audit.chains);
    const w=s.writing;
    fields(w,'writeBatches chunksWritten writePeak writeInline writeErrors');
    for(const n of Object.values(w))uint(n);
    assert.equal(typeof s.parallel,'boolean');
    if(t.mode!=='auto')assert.equal(s.parallel,false);
    assert.equal(w.writeErrors+w.writeInline,0);
    if(s.parallel){
        uint(w.writeBatches,1);
        uint(w.chunksWritten,2*w.writeBatches,32*w.writeBatches);
        uint(w.writePeak,2,4);
    }else assert.equal(w.writeBatches+w.chunksWritten+w.writePeak,0);
    if(!indexed){assert.ok(!pacing);return}
    const x=s.tickIndex;
    assert.ok(x&&typeof s.lookup==='boolean');
    const section=has(x,'indexBlocks'),edits=has(x,'indexEdits');
    if(edits)assert.ok(section);
    fields(x,'indexPages indexHits indexMisses indexProbes mismatches'+(section?' indexBlocks indexFluids':'')+
        (edits?' indexEdits indexMarks':''));
    for(const v of Object.values(x))uint(v);
    assert.equal(x.mismatches,0);
    if(edits){
        uint(x.indexMarks,0,Math.min(x.indexEdits,64*x.indexPages));
        if(s.lookup&&t.windows===120)assert.ok(x.indexEdits>0&&x.indexMarks>0);
    }
    assert.equal(x.indexProbes,Math.min(x.indexHits,256)+Math.floor(x.indexHits/1024));
    if(t.mode!=='auto')assert.equal(s.lookup,false);
    if(s.lookup){
        assert.ok(x.indexHits>x.indexProbes&&x.indexProbes>0&&x.indexPages>0&&x.indexMisses>0);
        if(section&&t.windows===120)assert.ok(x.indexBlocks>0&&x.indexFluids>0);
    }else if(t.mode==='auto')assert.ok(Object.values(x).every(v=>!v));
    if(!pacing)return;
    assert.ok(section&&typeof s.paced==='boolean');
    const p=s.autosave;
    assert.ok(p);
    const middle=has(p,'middleScans');
    fields(p,'saveTick saveScans saveChecks saveWrites savePending savePeak saveExpired saveYields saveErrors'+
        (middle?' middleScans middleWrites lateWrites steadyPeak':''));
    for(const v of Object.values(p))uint(v);
    uint(p.saveTick,t.summary.ticks);
    assert.equal(p.saveErrors,0);
    uint(p.savePeak,0,3);
    uint(p.savePending,0,65536);
    const cycles=Math.floor(p.saveTick/6000)+1;
    assert.ok(p.saveScans<=(middle?3:2)*cycles);
    if(middle){
        uint(p.middleScans,0,Math.min(p.saveScans,cycles));
        uint(p.middleWrites,0,p.middleScans*65536);
        uint(p.steadyPeak,0,Math.min(2,p.savePeak));
        assert.ok(p.middleWrites+p.lateWrites<=p.saveWrites);
        assert.equal(p.steadyPeak>0,p.middleWrites+p.lateWrites>0);
        // A pass can legitimately find a clean snapshot after vanilla has saved.
        if(s.paced&&t.windows===120)assert.ok(p.middleScans>0);
    }
    assert.ok(p.saveChecks+p.savePending+p.saveExpired<=65536*p.saveScans);
    assert.ok(p.saveChecks<=p.saveTick*48&&p.saveWrites<=p.saveChecks&&p.saveYields<=p.saveTick);
    assert.ok(p.saveWrites<=p.savePeak*p.saveTick&&p.savePeak<=p.saveWrites);
    if(t.mode!=='auto')assert.equal(s.paced,false);
    assert.equal(p.savePeak>0,p.saveWrites>0);
    if(s.paced&&p.saveTick>6000)assert.ok(p.saveScans>=2&&p.saveChecks>0);
    if(!s.paced&&t.mode==='auto')assert.equal(p.saveScans+p.saveYields,0);
}

// Fail-closed replay of the published measurements and optional private receipts.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {summarize,validate,readTrial} from './travel-proof.mjs';
const [folder]=process.argv.slice(2);
let trials;
if(folder){
    const labels=fs.readdirSync(folder).filter(s=>s.endsWith('-audit.json')).map(f=>f.slice(0,-11));
    assert.ok(labels.length>0);
    trials=labels.map(label=>readTrial(folder,label));
}else trials=JSON.parse(fs.readFileSync('docs/results/v0.5.9/travel.json','utf8')).trials;
const base=trials.find(t=>t.layout==='soak'&&t.route==='prepare'&&t.players===60&&t.mode==='auto');
assert.ok(base,'missing continuous run');
for(const trial of trials)validate(trial);
const bad=[
    t=>t.players++,
    t=>t.windows--,
    t=>t.route='cold',
    t=>t.layout='barrels',
    t=>t.intervals[0][0]--,
    t=>t.intervals[0][1]=0,
    t=>t.intervals[0][2]=999,
    t=>t.intervals[0][3]=-1,
    t=>t.intervals[0][4]=9999,
    t=>t.intervals[0][5]=0,
    t=>t.intervals[0][6]=-1,
    t=>t.intervals[0][7]=null,
    t=>t.intervals[0][8]=-1,
    t=>t.intervals[0][9]=-1,
    t=>t.intervals[0][10]=25,
    t=>t.intervals[0].push('extra'),
    t=>t.intervals.pop(),
    t=>t.intervals.reverse(),
    t=>t.stages[1].ticks++,
    t=>t.stages[0].name='unknown',
    t=>t.stages[1].over100=9999,
    t=>t.stages.pop(),
    t=>t.positions++,
    t=>t.steps--,
    t=>t.audit.cows++,
    t=>t.audit.items--,
    t=>t.audit.chains--,
    t=>t.audit.files=0,
    t=>t.audit.file='unexpected field',
    t=>t.entityPeak=12,
    t=>t.hopperPeak=0,
    t=>t.firstTick++,
    t=>t.mode='off',
    t=>t.receipt='unverified',
    t=>t.summary.mspt++,
    t=>t.summary.ticks--,
    t=>t.summary.over100++,
    t=>t.summary.durationMs--,
    t=>t.note='unexpected metadata'
];
for(const [i,f] of bad.entries()){
    const copy=structuredClone(base);
    f(copy);
    assert.throws(()=>validate(copy),assert.AssertionError,'altered trial '+i);
}
let raw=0;
if(folder){
    const name=fs.readdirSync(folder).find(n=>n.endsWith('-audit.json')&&
        JSON.parse(fs.readFileSync(path.join(folder,n))).hash===base.receipt);
    const value=JSON.parse(fs.readFileSync(path.join(folder,name.replace('-audit',''))));
    const edits=[
        r=>r.stats.timeline[2].span.cursor++,
        r=>r.stats.farm.transferred.pop(),
        r=>r.stats.farm.itemsBefore--,
        r=>r.stats.farm.itemsAfter++,
        r=>r.rows[0].players--,
        r=>r.rows[0].elapsedTicks=99,
        r=>r.rows[0].span.intervalMax++,
        r=>r.rows[0].errors++,
        r=>r.rows[0].tick[0].gaps++,
        r=>r.rows[0].cpu.jvmCores=NaN,
        r=>r.failed='interrupted',
        r=>r.errors.push('closed'),
        r=>r.exitCode=1,
        r=>r.logErrors=1,
        r=>r.saved=false
    ];
    for(const f of edits){
        const r=structuredClone(value);
        f(r);
        assert.throws(()=>summarize(r,base.audit,base.receipt),assert.AssertionError);
        raw++;
    }
}
console.log('PASS',trials.length,'verified comparisons,',bad.length,'public and',raw,'private alterations rejected');

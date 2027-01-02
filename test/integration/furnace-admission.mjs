// Real furnace ticks while earlier owner captures delay admission to a free cell.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {checkFixture} from './forge-matrix.mjs';
import {lab,nums} from './lab.mjs';
import {preflight} from './test-policy.mjs';

const [fixture,profile,...extra]=process.argv.slice(2);
assert.ok(fixture && /^[a-z0-9-]{1,30}$/.test(profile||'') && !extra.length,
    'node test/integration/furnace-admission.mjs <v2-probe> <fresh profile>');
preflight(fixture);
const core='regionforge-1.20.1-0.5.9.jar',probe='regionforgeprobe.jar';
const inventory=checkFixture(fixture,'v2-probe',core,probe);
assert.deepEqual(Object.keys(inventory).sort(),[core,probe]);
async function exercise({batch,until,wait,text}){
    await batch(['forceload add -384 -384','forceload add 384 384']);
    await until('execute if loaded -382 80 -382 if loaded 386 80 386 run say RF_COOK_READY',
        out=>out.includes('RF_COOK_READY'));
    const initial=await batch('regionforge status');
    assert.match(initial,/\bindependentFurnaces=true\b/);
    assert.equal(nums(initial).cookFrames,0);
    const from=text().length;
    assert.match(await batch('rfcookadmission'),/RF_COOK_ADMISSION_ARMED/);
    await wait('RF_COOK_SAMPLE captured=5 ',from,10000);
    const pending=nums(await batch('regionforge status'));
    assert.ok(pending.cookFrames>0 && pending.clockPending>1,'missing admission backlog');
    assert.equal(pending.cookSteps,0,'furnace already admitted');
    await wait('RF_COOK_ADMISSION_END ',from,30000);
    const final=nums(await batch('regionforge status'));
    const lines=text().slice(from).split(/\r?\n/);
    const samples=lines.filter(line=>line.includes('RF_COOK_SAMPLE ')).map(nums);
    const end=nums(lines.find(line=>line.includes('RF_COOK_ADMISSION_END ')));
    assert.equal(end.committed,24,'load generators did not finish');
    const burning=samples.slice(samples.findIndex(r=>r.burn>0));
    assert.equal(burning[0].cook,1,'first smelting tick');
    assert.equal(burning[0].burn,1600,'one coal');
    const delayed=burning.filter(r=>r.captured<24);
    assert.ok(delayed.length>=10 && delayed.length<=30,'expected 10–30 ticks awaiting admission');
    console.log('pending',delayed[0],delayed.at(-1),'regional steps',final.cookSteps);
    for (const [i,row] of burning.entries()) {
        const where='at game tick '+row.tick;
        assert.ok(row.iron===0 || row.iron===1,where);
        assert.equal(row.input+row.iron,1,where);
        assert.equal(row.fuel,0,where);
        if (row.iron) assert.equal(row.cook,0,where);
        else assert.ok(row.cook>=1 && row.cook<200,where);
        if (!i) continue;
        const prev=burning[i-1];
        assert.equal(row.tick,prev.tick+1,'missing sample '+where);
        const step=row.cook-prev.cook+200*(row.iron-prev.iron);
        assert.ok(step===0 || step===1,'duplicate or reversed cooking '+where);
        assert.equal(prev.burn-row.burn,prev.iron ? 1 : step,'fuel drift '+where);
        if (row.captured<24) assert.equal(step,1,'vanilla cooking stalled before admission '+where);
    }
    assert.equal(burning.find(r=>r.iron)?.burn,1401,'wrong fuel at recipe completion');
    assert.ok(burning.slice(-6).every(r=>r.iron===1),'expected one stable iron ingot');
    assert.ok(final.cookSteps>=100,'regional cooking did not resume');
    assert.equal(final.clockErrors,0);
    assert.equal(final.cookRejected,0);
    return {pending,final,delayedTicks:delayed.length,samples};
}

const props=path.join(fs.realpathSync(fixture),'server.properties');
function regular(){
    const stat=fs.lstatSync(props);
    assert.ok(stat.isFile()&&stat.nlink===1);
}
regular();
const original=fs.readFileSync(props);
try{
    const {session,save,results}=lab(fixture,profile,'probe','cookadmission');
    assert.deepEqual(results.sha256,inventory);
    await session(exercise);
    assert.deepEqual(checkFixture(fixture,'v2-probe',core,probe),inventory);
    save();
}finally{
    regular();
    fs.writeFileSync(props,original);
}

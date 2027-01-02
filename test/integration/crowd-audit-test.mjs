// Replay negative controls against a completed local crowd world without writing to it.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {inspectCrowdSave} from './crowd-audit.mjs';
const [directory,label]=process.argv.slice(2);
assert.match(label,/^[a-z][a-z0-9-]{0,23}$/);
const root=fs.realpathSync(directory);
const before=fs.readFileSync(path.join(root,'test-results','rf-crowd-'+label+'.json'),'utf8');
const receipt=JSON.parse(before);
const proof=inspectCrowdSave(root,receipt);
assert.equal(proof.cows,receipt.stats.farm.cows);
assert.equal(proof.items,receipt.stats.farm.itemsAfter);
const controls=[
    r=>r.stats.farm.transferred[0]++,
    r=>r.stats.farm.transferred.pop(),
    r=>r.stats.farm.itemsAfter--,
    r=>r.stats.farm.itemsBefore++,
    r=>r.stats.farm.hoppers++,
    r=>r.stats.farm.cows--,
    r=>r.stats.farm.areas++,
    r=>r.stats.positions--,
    r=>r.stats.layout='unknown',
    r=>r.terrain='unknown',
    r=>r.floor=299,
    r=>r.view=5,
    r=>r.terrain=r.terrain==='normal'?'flat':'normal',
    r=>r.count+=4,
    r=>r.errors.push('disconnect'),
    r=>r.logErrors++,
    r=>r.exitCode=1,
    r=>r.saved=false,
    r=>r.label='../another-world'
];
for(const corrupt of controls){
    const r=JSON.parse(before);
    corrupt(r);
    assert.throws(()=>inspectCrowdSave(root,r),assert.AssertionError);
}
console.log('PASS',proof.cows,'cows',proof.chains,'chains',proof.items,'items and',controls.length,'rejected records');

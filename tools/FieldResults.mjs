// Regenerate anonymized E5 measurements from private, stopped-world receipts.
// --check is offline and only needs the public repository.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readTrial} from '../test/integration/travel-proof.mjs';
import {renderField} from './FieldReport.mjs';
import {profiles,context,builds,tps,verifyField} from './field-model.mjs';

const destination='docs/results/v0.5.9/travel.json';
const digest=b=>createHash('sha256').update(b).digest('hex');
const json=f=>JSON.parse(fs.readFileSync(f,'utf8'));
const [action='--check',folder,...extra]=process.argv.slice(2);
const collect=action==='--collect',inspect=action==='--inspect';
assert.ok(!extra.length&&((collect||inspect)?folder:action==='--check'&&!folder));
const source=folder?{...context,trials:profiles.map(({label})=>readTrial(folder,label))}:json(destination);
const {trials}=verifyField(source);
// This archive ends at development build J. A later integration index can
// describe a different core, so pin the original comparison independently.
assert.equal(digest(JSON.stringify(source)),'1643547ce843031708a79b478697fe01b5cded3bf54a21d88742ad4a823d2736',
    'Historical E5 measurements differ from the reviewed build J archive');
const report='docs/E5.html',html=renderField(source);
if(collect){
    assert.equal(builds.j,digest(fs.readFileSync('build/regionforge-1.20.1-0.5.9.jar')));
    const text=JSON.stringify(source,null,2).replace(/\[\n(?: +[.\d]+,?\n){14} +\]/g,
        line=>JSON.stringify(JSON.parse(line)));
    assert.deepEqual(JSON.parse(text),source);
    fs.mkdirSync(path.dirname(destination),{recursive:true});
    fs.writeFileSync(destination,text+'\n');
    fs.writeFileSync(report,html);
}else{
    if(inspect)assert.deepEqual(source,json(destination));
    assert.equal(digest(fs.readFileSync(report,'utf8').replaceAll('\r\n','\n')),digest(html),'E5 report differs from the verified data');
}
for(const [i,t] of trials.entries())if(t.windows===120){
    const s=t.summary;
    console.log(profiles[i].label,tps(t).toFixed(3),'TPS',s.mspt,'MSPT',s.minTps,'min TPS',s.maxInterval,'ms max',s.over100,'over 100 ms');
}
console.log('PASS',trials.length,'trials,',trials.reduce((n,t)=>n+t.positions,0),'position checks,',
    trials.filter(t=>t.storage).length,'region scans,',trials.reduce((n,t)=>n+(t.storage?.regions.chunks??0),0),'chunks');

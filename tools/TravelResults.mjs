// Offline, fixed set of E5 trials for one candidate binary. The input directory
// contains stopped-world receipts, never full logs or a server installation.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {columns,readTrial,validate} from '../test/integration/travel-proof.mjs';
import {renderTravel} from './TravelReport.mjs';

const profiles=[
    ['cold-c-one',40,6,'auto','cold'],
    ['cold-c-r2',40,6,'auto','cold'],
    ['cold-c-r3',40,6,'auto','cold'],
    ['prep-c-now',40,4,'auto','prepare'],
    ['prep-c-r2-now',40,6,'auto','prepare'],
    ['prep-c-r3-now',40,6,'auto','prepare'],
    ['cold60-auto-a',60,8,'auto','cold'],
    ['cold60-off-a',60,8,'off','cold'],
    ['prep60-b1-now',60,8,'auto','prepare'],
    ['prep60-long-now',60,120,'auto','prepare'],
    ['cold60-long-off',60,120,'off','cold'],
    ['cold60-long-auto',60,120,'auto','cold']
];
const version='0.5.8',mod='regionforge-1.20.1-'+version+'.jar';
const destination='docs/results/v'+version+'/travel.json';
const context={version,minecraft:'1.20.1',forge:'47.4.32',java:17,cpu:'Xeon E5-2666 v3',
    logicalProcessors:20,workers:8,maxHeapGiB:4,viewDistance:4,simulationDistance:4,
    terrain:'flat',spacing:320,plugins:0,otherMods:0,columns};
const sha=bytes=>createHash('sha256').update(bytes).digest('hex');
const [action='--check',folder,extra]=process.argv.slice(2);
assert.ok(!extra&&((action==='--check'&&!folder)||(action==='--collect'&&folder)));
const fromLab=action==='--collect';
const result=fromLab?{...context,trials:profiles.map(([name])=>readTrial(folder,name))}:
    JSON.parse(fs.readFileSync(destination,'utf8'));
const {trials,...settings}=result;
assert.deepEqual(settings,context);
assert.equal(trials.length,profiles.length);
assert.equal(new Set(trials.map(t=>t.receipt)).size,profiles.length);
const core=fromLab?sha(fs.readFileSync(path.join('build',mod))):
    JSON.parse(fs.readFileSync('docs/results/v'+version+'/index.json')).modSha256;
for(const [i,t] of trials.entries()){
    validate(t);
    assert.equal(t.core,core);
    const [,count,windows,mode,route]=profiles[i];
    assert.deepEqual([t.players,t.windows,t.mode,t.route],[count,windows,mode,route]);
    assert.equal(t.layout,windows===120?'soak':count===40?'chests':'barrels');
    if(windows===120){
        assert.equal(t.coverage,'continuous');
        assert.ok(t.firstTick<6000&&t.intervals.at(-1)[0]>12000);
    }
}
const page=renderTravel(result);
const report='docs/TRAVEL.html';
if(fromLab){
    fs.mkdirSync(path.dirname(destination),{recursive:true});
    // Keep the numeric timeline compact while leaving fields readable.
    const text=JSON.stringify(result,null,2).replace(/\[\n(?: +[.\d]+,?\n){14} +\]/g,
        line=>JSON.stringify(JSON.parse(line)));
    assert.deepEqual(JSON.parse(text),result);
    fs.writeFileSync(destination,text+'\n');
    fs.writeFileSync(report,page);
}else{
    assert.equal(fs.readFileSync(report,'utf8').replaceAll('\r\n','\n'),page,'Travel report is stale');
}
for(const t of trials.filter(t=>t.players===60)){
    const s=t.summary;
    console.log(t.mode,t.route,t.windows,t.coverage,s.ticks,s.mspt,s.highestP95,s.maxInterval,s.over100,s.jvmCores);
}
console.log('PASS',trials.length,'travel trials,',trials.reduce((n,t)=>n+t.positions,0),'server-side position checks');

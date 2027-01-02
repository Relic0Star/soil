// node test/integration/energy-plan.mjs <v2-api or v2-inventory> <fresh label> [--industrial]
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {planningFixture} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';

const {root,profile,mode,verifyFiles,review}=planningFixture(process.argv.slice(2));
const status='regionforge status';
// Outcome, sided capability queries, energy getters, commit callbacks.
// A complete pass resolves the face once and checks it again after each of four getters.
const expected={
    OFF:               ['STOPPED',0,0,0],
    RESET_CAPTURE:     ['STOPPED',1,1,0],
    MISSING:           ['UNLOADED',1,0,0],
    INVALIDATE_CAPTURE:['UNLOADED',1,1,0],
    SWAP_CAPTURE:      ['UNLOADED',2,1,0],
    NEW_WRAPPER:       ['COMMITTED',10,8,1],
    REENTER:           ['COMMITTED',10,8,1],
    STORED:            ['STALE',6,5,0],
    CAPACITY:          ['STALE',7,6,0],
    RECEIVE:           ['STALE',8,7,0],
    EXTRACT:           ['STALE',9,8,0],
    INVALIDATE:        ['STALE',5,4,0],
    PROVIDER:          ['STALE',6,4,0],
    SWAP_DURING_READ:  ['STALE',10,8,0],
    REPLACE:           ['STALE',5,4,0],
    CANCEL:            ['CANCELLED',5,4,0],
    CANCEL_READ:       ['CANCELLED',6,5,0],
    READ:              ['EXPECTED_ERROR',1,1,0],
    VALIDATE:          ['EXPECTED_ERROR',6,5,0],
    COMMIT:            ['EXPECTED_ERROR',10,8,1],
    AFTER:             ['COMMITTED',10,8,1]
};

function inspect(log){
    assert.doesNotMatch(log,/RF_ENERGY_(?:LATE|TRANSFER)/);
    assert.deepEqual(log.match(/RF_ENERGY_THREAD[^\r\n]*/g),['RF_ENERGY_THREAD rejected=true queries=0']);
    const jobs=(log.match(/RF_ENERGY_RESULT[^\r\n]*/g)??[]).map(line=>{
        const row=/^RF_ENERGY_RESULT sample=(\w+) outcome=(\w+) queries=(\d+) reads=(\d+) commits=(\d+) owner=true closed=true$/.exec(line);
        assert.ok(row,line);
        const [,sample,outcome,queries,reads,commits]=row;
        assert.deepEqual([outcome,+queries,+reads,+commits],expected[sample],sample);
        return {sample,outcome,queries:+queries,reads:+reads,commits:+commits,owner:true,closed:true};
    });
    assert.deepEqual(jobs.map(j=>j.sample).sort(),Object.keys(expected).sort());
    return jobs;
}

async function exercise({batch,until,text}){
    await batch('forceload add 384 384');
    await until('execute if loaded 384 79 384 run say RF_ENERGY_READY',s=>s.includes('[Server] RF_ENERGY_READY'));
    assert.match(await batch(['regionforge off',status]),/\bblockEntityClocks=false\b/);
    assert.match(await batch('rfenergyplan stopped'),/RF_ENERGY_RESULT sample=OFF outcome=STOPPED queries=0 reads=0 /);
    const active=await batch(['regionforge auto',status,'regionforge compat']);
    assert.match(active,/\bmachines=false\b/);
    const policy=await review(batch,active);
    const count=Object.keys(expected).length;
    const drained=n=>until(status,s=>nums(s).blockJobs===0 && text().includes('RF_ENERGY_THREAD')
        && (text().match(/RF_ENERGY_RESULT/g)??[]).length>=n,20000);
    await batch('rfenergyplan start');
    await drained(count-1);
    // Submit a fresh job after all three controlled failures have unwound.
    assert.doesNotMatch(text(),/RF_ENERGY_RESULT sample=AFTER /);
    await batch('rfenergyplan after');
    await drained(count);
    const final=await batch([status,'regionforge compat']);
    assert.match(final,/\bmachines=false\b/);
    assert.deepEqual(await review(batch,final),policy);
    const {blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors}=nums(final);
    assert.deepEqual([blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors],[0,3,10,1,3,0]);
    return {offOwnerRejected:true,blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,errors,...policy};
}

verifyFiles();
const props=path.join(root,'server.properties');
const regular=()=>{const st=fs.lstatSync(props);assert.ok(st.isFile()&&st.nlink===1)};
regular();
const original=fs.readFileSync(props);
let fixture;
try{
    fixture=lab(root,profile,mode,'energyplan');
    verifyFiles(fixture.results.sha256);
    let transcript;
    await fixture.session(io=>{
        transcript=io.text;
        return exercise(io);
    });
    // Include callbacks emitted during the final flush and shutdown.
    fixture.results.runs[0].jobs=inspect(transcript());
    verifyFiles(fixture.results.sha256);
}finally{
    regular();
    fs.writeFileSync(props,original);
    assert.deepEqual(fs.readFileSync(props),original);
}
fixture.save();

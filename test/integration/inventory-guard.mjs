// node test/integration/inventory-guard.mjs <v2-api or v2-inventory> <fresh profile> [--industrial]
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {planningFixture} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';

const {root,profile,mode,verifyFiles,review}=planningFixture(process.argv.slice(2));
const expected={OFF:'STOPPED',RESET_CAPTURE:'STOPPED',INVALIDATE_CAPTURE:'UNLOADED',
    MISSING:'UNLOADED',SLOTS:'OVERLOADED',BYTES:'OVERLOADED',
    HANDLER:'STALE',SWAP_DURING_READ:'STALE',LIMIT:'STALE',COUNT:'STALE',READ:'EXPECTED_ERROR',VALIDATE:'EXPECTED_ERROR',
    CANCEL:'CANCELLED',CANCEL_LIMIT:'CANCELLED',INVALIDATE_LIMIT:'STALE',CANCEL_RESOLVE:'CANCELLED',
    COMMIT:'EXPECTED_ERROR',AFTER:'COMMITTED'};
const status='regionforge status',count=Object.keys(expected).length;

async function exercise({batch,until,text}){
    await batch('forceload add 384 384');
    await until('execute if loaded 384 79 384 run say RF_GUARD_READY',out=>out.includes('RF_GUARD_READY'));
    assert.match(await batch(['regionforge off',status]),/\bblockEntityClocks=false\b/);
    assert.match(await batch('rfinventoryguard stopped'),/RF_GUARD_RESULT sample=OFF outcome=STOPPED queries=0 /);
    const active=await batch(['regionforge auto',status,'regionforge compat']);
    const policy=await review(batch,active);
    await batch('rfinventoryguard start');
    const done=n=>until(status,s=>nums(s).blockJobs===0 && text().includes('RF_GUARD_THREAD')
        && (text().match(/RF_GUARD_RESULT/g)||[]).length>=n,20000);
    await done(count-1);
    // A fresh plan must still succeed after errors during capture, validation and delivery.
    await batch('rfinventoryguard after');
    const final=nums(await done(count));
    const {blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors}=final;
    const log=text();
    // Wait for validation to unwind. A synchronous completion can precede a forbidden getter.
    assert.deepEqual(log.match(/RF_GUARD_LATE [^\r\n]*/g)||[],[]);
    assert.deepEqual([blockJobs,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors],[0,1,8,2,3]);
    assert.equal((log.match(/RF_GUARD_THREAD/g)||[]).length,1);
    assert.match(log,/RF_GUARD_THREAD rejected=true queries=0\b/);
    assert.equal((log.match(/RF_GUARD_RESULT/g)||[]).length,count);
    const jobs=[];
    for(const [sample,outcome] of Object.entries(expected)){
        const rows=[...log.matchAll(new RegExp('RF_GUARD_RESULT sample='+sample+
            ' outcome=(\\w+) queries=(\\d+) commits=(\\d+) owner=(\\w+) closed=(\\w+)','g'))];
        assert.equal(rows.length,1,sample);
        const [,actual,queries,commits,owner,closed]=rows[0];
        assert.deepEqual([actual,+commits,owner,closed],[outcome,['COMMIT','AFTER'].includes(sample)?1:0,'true','true'],sample);
        assert.equal(+queries===0,sample==='OFF',sample);
        if(['CANCEL','CANCEL_LIMIT','INVALIDATE_LIMIT'].includes(sample))assert.equal(+queries,2,sample);
        if(sample==='CANCEL_RESOLVE')assert.equal(+queries,3,sample);
        jobs.push({sample,outcome,queries:+queries,commits:+commits});
    }
    if(mode==='strict')assert.deepEqual(await review(batch,await batch(status)),policy);
    return {jobs,offOwnerRejected:true,blockJobCommits,blockJobRetired,blockJobRejected,blockJobErrors,...policy};
}

verifyFiles();
const props=path.join(root,'server.properties');
const regular=()=>{const st=fs.lstatSync(props);assert.ok(st.isFile()&&st.nlink===1)};
regular();
const original=fs.readFileSync(props);
try{
    const {session,save,results}=lab(root,profile,mode,'inventoryguard');
    verifyFiles(results.sha256);
    await session(exercise);
    verifyFiles(results.sha256);
    save();
}finally{
    regular();
    fs.writeFileSync(props,original);
}

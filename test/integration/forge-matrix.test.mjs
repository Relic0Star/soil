// Offline contract checks. No Forge installation or EULA changes.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {cases} from './cases.mjs';
import {forgeMatrix,checkMods,expectedMods,finishMatrix} from './forge-matrix.mjs';
import {readFrozen} from './handoff-pages.mjs';

const base=cases('fresh');
const plan=forgeMatrix('fresh');
assert.equal(base.length,147);
assert.deepEqual(cases('fresh'),base);
assert.equal(plan.length,30);
for(const name of ['file','world','id'])assert.equal(new Set(plan.map(c=>c[name])).size,plan.length);
assert.deepEqual(plan.filter(c=>base.some(b=>b.id===c.id)),base.filter(b=>plan.some(c=>b.id===c.id)));
assert.equal(plan.filter(c=>c.script==='compat-report').length,10);
assert.equal(plan.filter(c=>c.script==='climbing').length,3);
assert.equal(plan.filter(c=>c.script==='handoffs').length,3);
assert.throws(()=>forgeMatrix('../unsafe'));
assert.throws(()=>expectedMods('v2-unlisted'));
const pack=expectedMods('v2-create');
assert.equal(pack.length,8);
assert.equal(expectedMods('v2-mods').length,7);
assert.equal(expectedMods('v2-extra').length,4);
assert.equal(expectedMods('v2-strict').length,3);
assert.equal(expectedMods('v2-utility').length,3);
assert.equal(expectedMods('v2-main').length,0);
const valid=Object.fromEntries(pack.map(m=>[m.filename,m.sha512]));
checkMods('v2-create',valid);
assert.throws(()=>checkMods('v2-mods',valid));
assert.throws(()=>checkMods('v2-create',{...valid,'extra.jar':'unreviewed'}));
assert.throws(()=>checkMods('v2-create',{...valid,[pack[0].filename]:'altered'}));
assert.throws(()=>checkMods('v2-create',{}));
console.log('PASS Forge matrix plan and locked mod sets');

// Use inert text in a private directory. No game code is loaded or executed.
function example(t,id='auto') {
    const tmp=fs.realpathSync(os.tmpdir());
    const root=fs.mkdtempSync(path.join(tmp,'soil-matrix-'));
    t.after(()=>{
        assert.equal(fs.realpathSync(root),root);
        assert.equal(path.dirname(root),tmp);
        fs.rmSync(root,{recursive:true});
    });
    const row=plan.find(c=>c.id===id);
    const core='regionforge-1.20.1-0.5.9.jar';
    const write=(name,data)=>fs.writeFileSync(path.join(root,name),data);
    const hash=data=>crypto.createHash('sha256').update(data).digest('hex');
    const digest=hash('core'),probe=hash('probe');
    fs.mkdirSync(path.join(root,'mods'));
    fs.mkdirSync(path.join(root,'test-results'));
    write('.regionforge-test-only','Disposable test server.\n');
    write('mods/'+core,'core');
    const set={[core]:digest};
    if(row.fixture==='v2-probe') {
        set['regionforgeprobe.jar']=probe;
        write('mods/regionforgeprobe.jar','probe');
    }
    const record=()=>{
        const data=JSON.stringify({world:row.world,mode:row.mode,runs:[{}],sha256:set});
        write('test-results/'+row.file+'.json',data);
        write(row.id+'.pass.json',JSON.stringify({test:row,summary:hash(data),digest,probe}));
    };
    record();
    const audit='test-results/'+row.world+'-anvil.json';
    const valid={world:row.world,mode:row.audit,passed:true};
    const finish=()=>finishMatrix(root,[row],new Map([[row.fixture,root]]),digest,probe);
    return {write,record,set,finish,valid,audit,hash,index:path.join(root,'forge-matrix.json')};
}

test('reject changed JARs even with unchanged marker and summary',t=>{
    const {write,finish,valid,audit}=example(t,'live');
    write(audit,JSON.stringify(valid));
    write('mods/regionforgeprobe.jar','changed');
    assert.throws(finish,/probe/i);
});

test('bind every JAR in the recorded inventory and reject extras on disk',t=>{
    const {write,record,set,finish,valid,audit}=example(t);
    write(audit,JSON.stringify(valid));
    set['extra.jar']='absent';
    record();
    assert.throws(finish,/inventory/i);
    delete set['extra.jar'];
    record();
    write('mods/extra.jar','unlisted');
    assert.throws(finish,/locked mod set/);
});

test('verify required audit metadata and bind the audit bytes across resumes',t=>{
    // Keep the synthetic one-row example out of real suite progress logs.
    t.mock.method(console,'log',()=>{});
    const {write,finish,valid,audit,hash,index}=example(t);
    assert.throws(finish,{code:'ENOENT'});
    for(const invalid of [{passed:false},{mode:'wrong'},{world:'wrong'}]) {
        write(audit,JSON.stringify({...valid,...invalid}));
        assert.throws(finish,/audit/i);
    }
    const bytes=JSON.stringify(valid);
    write(audit,bytes);
    finish();
    assert.equal(JSON.parse(fs.readFileSync(index)).tests[0].auditSha256,hash(bytes));
    finish();
    write(audit,bytes+'\n');
    assert.throws(finish,/auditSha256/);
});

test('a frozen handoff page must make progress',async()=>{
    const pages=stuck=>{
        let calls=0;
        return async()=>{
            if(++calls>2)throw Error('requested a stalled page again');
            const events=Array.from({length:calls===1?32:stuck?0:1},(_,i)=>({
                type:'handoff',sequence:calls===1?33-i:1,timestampMs:1,outcome:'SUCCESS',
                sourceThread:'RegionForge-Region-1',sourceId:1,targetId:2,queueUs:1,executionUs:1,
                totalUs:2,operation:'JUMP_EVENT'}));
            const head={type:'handoffs',schema:1,unavailable:0,returned:events.length,total:33,
                retained:33,overwritten:0,recording:false,nextBefore:calls===1||stuck?2:0};
            return [head,...events].map(r=>JSON.stringify(r)).join('\n');
        };
    };
    assert.equal((await readFrozen(pages(false))).rows.length,33);
    await assert.rejects(readFrozen(pages(true)),/incomplete handoff page/i);
});

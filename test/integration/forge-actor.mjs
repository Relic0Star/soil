// node test/integration/forge-actor.mjs <fresh v2-api or v2-probe> <tag>
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {lab,nums} from './lab.mjs';
import {planningFixture} from './inventory-pack.mjs';

const [folder,tag,...extra]=process.argv.slice(2);
assert.ok(folder && /^[a-z0-9-]{1,24}$/.test(tag??'') && !extra.length);
const {root,verifyFiles}=planningFixture([folder,tag]);
const snapshots=['submitEntity','submitIndependentEntity'];
const players=['afterPlayer','simulatePlayer','afterEntity','simulateEntity'];
const armed='RF_ACTOR_ARMED owner=true indexed=false listed=false connected=false';
const registered='RF_ACTOR_REGISTERED owner=true indexed=true listed=false connected=false';
const removed='RF_ACTOR_REMOVED owner=true indexed=false listed=false removed=true';
const result=(stage,api,outcome)=>'RF_ACTOR_RESULT phase='+stage+' api='+api+' outcome='+outcome+' owner=true';
function evidence(rows){
    assert.equal(rows[0],armed);
    assert.equal(rows[3],registered);
    assert.deepEqual(rows.slice(1,3).sort(),snapshots.map(api=>result('absent',api,'UNLOADED')).sort());
    assert.deepEqual(rows.slice(-2),[removed,'RF_ACTOR_DONE']);
    const middle=rows.slice(4,-2);
    assert.equal(middle.length,10);
    for(const api of snapshots)assert.deepEqual(middle.filter(s=>s.includes(' api='+api+' ')),[
        'RF_ACTOR_CAPTURE api='+api+' owner=true target=true',
        'RF_ACTOR_COMMIT api='+api+' owner=true target=true value=42',
        result('indexed',api,'COMMITTED')
    ]);
    for(const api of players)assert.ok(middle.includes(result('indexed',api,'UNLOADED')));
}
function privateFile(name){
    const file=path.join(root,name),st=fs.lstatSync(file);
    assert.ok(st.isFile() && st.nlink===1 && fs.realpathSync(file)===file,name);
    return file;
}
verifyFiles();
const original=fs.readFileSync(privateFile('server.properties'));
const agreement=fs.readFileSync(privateFile('eula.txt'));
for(const key of ['server-ip=127.0.0.1','online-mode=true','enable-query=false','enable-rcon=false'])
    assert.ok(original.toString().split(/\r?\n/).includes(key),key);
let run,transcript;
try{
    run=lab(root,tag,'actor-check','actor-check');
    verifyFiles(run.results.sha256);
    await run.session(async({batch,wait,text})=>{
        transcript=text;
        const status=await batch(['list','regionforge status']);
        assert.ok(status.includes('There are 0 of a max of 4 players online'));
        const before=nums(status);
        const guard=run.results.policy?.includes('trusted-mods=regionforgeprobe')?'open':'unreviewed-mods';
        assert.ok(status.includes('liveGuard='+guard+' '));
        const from=text().length;
        await batch('rfactorprobe arm');
        await wait('RF_ACTOR_DONE',from,10000);
        const final=await batch(['list','regionforge status']);
        assert.ok(final.includes('There are 0 of a max of 4 players online'));
        const s=nums(final);
        for(const k of ['playerSessions','playerTimers','playerSimulations','entityJobs','residentCount',
            'clockPending','modPending','modErrors','clockErrors','entityJobErrors','playerCallbackErrors'])
            assert.equal(s[k],0,k);
        const delta={};
        for(const key of ['clockCommitted','clockSkipped','modCommitted','modSkipped']){
            delta[key]=s[key]-before[key];
            assert.equal(delta[key],1,key);
        }
        return {guard,delta};
    });
}finally{
    fs.writeFileSync(privateFile('server.properties'),original);
    assert.deepEqual(fs.readFileSync(privateFile('server.properties')),original);
    assert.deepEqual(fs.readFileSync(privateFile('eula.txt')),agreement);
}
verifyFiles();
const rows=transcript().split(/\r?\n/).filter(s=>s.startsWith('RF_ACTOR_'));
evidence(rows);
run.results.runs[0].rows=rows;
for(const name of ['playerdata','players','stats','advancements']){
    const data=path.join(root,run.results.world,name);
    if(fs.existsSync(data)){
        assert.ok(fs.lstatSync(data).isDirectory() && fs.realpathSync(data)===data,name);
        assert.deepEqual(fs.readdirSync(data),[],name);
    }
}
run.save();

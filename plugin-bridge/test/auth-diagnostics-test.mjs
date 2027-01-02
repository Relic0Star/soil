// Local protocol transcripts only. No plugins, game server or real accounts.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {authDiagnostics} from './auth-diagnostics.mjs';

const dir=fs.mkdtempSync(path.join(os.tmpdir(),'soil-auth-diagnostics-'));
const file=path.join(dir,'auth-failure.json');
const fake='not-a-real-secret-01',message='Private chat contents';
const privateText=[fake,message,'/register','ExamplePlayer','192.0.2.1','mock-token'];
const session=()=>({text:[],positions:[],slots:[],done:false,leaving:false,
    name:privateText[3],bot:{token:privateText[5]}});
function readSafe(raw) {
    for(const fragment of privateText)assert.ok(!raw.includes(fragment),'private data in diagnostic');
    const row=JSON.parse(raw);
    for(const key of ['elapsedMs','stageElapsedMs'])assert.ok(Number.isSafeInteger(row[key])&&row[key]>=0);
    assert.ok(row.elapsedMs>=row.stageElapsedMs);
    delete row.elapsedMs;
    delete row.stageElapsedMs;
    return row;
}
try {
    const lines=[],emit=line=>lines.push(line);
    const diag=authDiagnostics(file,false,emit),c=session();
    diag.begin('join',1,c);
    diag.step('register');
    c.text.push('Successfully registered','Successful login!');
    diag.finish();
    diag.fail(true);
    assert.ok(!diag.active&&!fs.existsSync(file));

    // Old success messages must not carry over to the next attempt on this connection.
    diag.begin('relogin',1,c);
    c.text.push('Successful login!');
    diag.step('login');
    c.text.push(...privateText);
    c.positions.push({text:message});
    c.slots.push({secret:fake});
    diag.fail(true);
    const saved=fs.readFileSync(file,'utf8');
    assert.deepEqual(readSafe(saved),{flow:'relogin',stage:'login',client:1,restart:false,
        loginNotice:false,registrationNotice:false,sessionActive:true,
        replies:privateText.length,positions:1,slots:1});
    c.text.push('Successful login!');
    diag.fail(false);
    const another=authDiagnostics(file,true,emit);
    another.begin('reconnect',1,c);
    another.fail(true);
    assert.equal(fs.readFileSync(file,'utf8'),saved);
    assert.deepEqual(lines,[]);
    fs.unlinkSync(file);

    const second=session(),probe=authDiagnostics(file,false,emit);
    probe.begin('join',2,second);
    probe.step('register');
    second.text.push(...privateText,'Successfully registered');
    second.done=true;
    probe.fail(true);
    assert.deepEqual(readSafe(fs.readFileSync(file,'utf8')),{flow:'join',stage:'register',client:2,restart:false,
        loginNotice:false,registrationNotice:true,sessionActive:false,
        replies:privateText.length+1,positions:0,slots:0});
    fs.unlinkSync(file);

    // A failed write can only emit the same allowlisted row, once.
    const missing=path.join(dir,fake,'missing.json'),fallback=authDiagnostics(missing,true,emit);
    fallback.begin('join',2,second);
    fallback.step('login');
    second.text.push(...privateText,'Successful login!');
    fallback.step('restore-inventory');
    fallback.fail(false);
    fallback.fail(false);
    assert.equal(lines.length,1);
    assert.match(lines[0],/^AUTH_FAILURE \{[^\r\n]+\}$/);
    assert.deepEqual(readSafe(lines[0].slice('AUTH_FAILURE '.length)),{flow:'join',stage:'restore-inventory',
        client:2,restart:true,loginNotice:true,registrationNotice:false,sessionActive:false,
        replies:privateText.length+1,positions:0,slots:0});
    for(const [flow,client,stage] of [[fake,1,'login'],['join',fake,'login'],['join',1,message]]) {
        const invalid=authDiagnostics(file,false,emit);
        invalid.begin(flow,client,c);
        invalid.step(stage);
        invalid.fail(true);
        assert.ok(!fs.existsSync(file));
    }
    assert.equal(lines.length,1);
    const invalidCount=authDiagnostics(file,false,emit);
    invalidCount.begin('join',1,{...c,slots:{length:fake}});
    invalidCount.fail(true);
    assert.ok(!fs.existsSync(file));
    const reconnect=authDiagnostics(file,false,emit);
    reconnect.begin('reconnect',1,{...session(),bot:undefined});
    reconnect.fail(true);
    assert.deepEqual(readSafe(fs.readFileSync(file,'utf8')),{flow:'reconnect',stage:'connect',client:1,
        restart:false,loginNotice:false,registrationNotice:false,sessionActive:false,replies:0,positions:0,slots:0});
    fs.unlinkSync(file);
    const broken=authDiagnostics(missing,false,()=>{throw Error(fake)});
    broken.begin('reconnect',1,c);
    assert.doesNotThrow(()=>broken.fail(true));
    console.log('PASS auth failure privacy, attempt isolation, exclusive write and fallback');
} finally {
    if(fs.existsSync(file))fs.unlinkSync(file);
    fs.rmdirSync(dir);
}

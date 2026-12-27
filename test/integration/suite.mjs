// Run one marked server at a time. Only write to a designated test workspace.
// Node 20+, Java 17. Never changes a user's EULA answer or mods.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {cases} from './cases.mjs';

const here=path.dirname(fileURLToPath(import.meta.url));
const root=path.resolve(here,'../..');
const [base='.work',prefix='r37',...only]=process.argv.slice(2);
const folder=fs.realpathSync(base);
const all=cases(prefix);
assert.ok(only.every(id=>all.some(c=>c.id===id)),'Unknown case name');
const todo=all.filter(c=>!only.length||only.includes(c.id));
const hash=file=>crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const mod='regionforge-1.20.1-0.3.7.jar', fixture='regionforgeprobe.jar';
const digest=hash(path.join(root,'build',mod));
const probe=hash(path.join(root,'build',fixture));
const dirs=new Map();
for(const test of todo) {
    const dir=fs.realpathSync(path.join(folder,test.fixture));
    assert.ok(fs.existsSync(path.join(dir,'.regionforge-test-only')),dir+' is not a test installation');
    assert.match(fs.readFileSync(path.join(dir,'eula.txt'),'utf8'),/^eula=true\s*$/mi);
    if(test.mode!=='baseline')assert.equal(hash(path.join(dir,'mods',mod)),digest,'Stale mod in '+dir);
    if(['v2-probe','v2-api','v2-scope','v2-noentity','v2-noblock','v2-machine','packet-guard','v2-immediate'].includes(test.fixture))assert.equal(hash(path.join(dir,'mods',fixture)),probe,'Stale fixture in '+dir);
    dirs.set(test.fixture,dir);
}
const logs=path.join(folder,'suite-'+prefix);
fs.mkdirSync(logs,{recursive:true});
function run(test,script,args) {
    const fd=fs.openSync(path.join(logs,test.id+'-'+script+'.log'),'a');
    try {
        const result=spawnSync(process.execPath,[path.join(here,script+'.mjs'),dirs.get(test.fixture),...args],
            {stdio:['ignore',fd,fd],windowsHide:true});
        if(result.error)throw result.error;
        assert.equal(result.status,0,script+' exit '+result.status);
    } finally { fs.closeSync(fd); }
}
const failed=[];
for(const test of todo) {
    const marker=path.join(logs,test.id+'.pass.json');
    const dir=dirs.get(test.fixture),summary=path.join(dir,'test-results',test.file+'.json');
    if(fs.existsSync(marker)){
        const old=JSON.parse(fs.readFileSync(marker,'utf8'));
        assert.equal(old.digest,digest,'Use a new prefix for a changed build');
        assert.equal(old.probe,probe,'Use a new prefix for a changed test mod');
        assert.equal(old.summary,hash(summary),'Result changed since pass');
        console.log('Previously passed',test.id);
        continue;
    }
    console.log('START',test.id,new Date().toISOString());
    try {
        assert.ok(!fs.existsSync(path.join(dir,test.world)),'Use a fresh profile for an existing world');
        run(test,test.script,test.args);
        const result=JSON.parse(fs.readFileSync(summary,'utf8'));
        if(test.mode!=='baseline')assert.equal(typeof result.sha256==='string'?result.sha256:result.sha256[mod],digest);
        if(test.audit)run(test,'audit',[test.world,test.audit]);
        fs.writeFileSync(marker,JSON.stringify({digest,probe,summary:hash(summary),test})+'\n',{flag:'wx'});
        console.log('PASS',test.id);
    }catch(err){
        console.error('FAIL',test.id,err.message);
        failed.push(test.id);
    }
}
if(failed.length){console.error('Failed:',failed.join(', '));process.exitCode=1;}
else console.log('PASS',todo.length,'integration cases');

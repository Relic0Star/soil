// Run one marked server at a time. Only write to a designated test workspace.
// Node 20+, Java 17. Never changes a user's EULA answer or mods.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {cases} from './cases.mjs';
import {preflight} from './test-policy.mjs';
import {forgeMatrix,checkFixture,finishMatrix} from './forge-matrix.mjs';

const here=path.dirname(fileURLToPath(import.meta.url));
const root=path.resolve(here,'../..');
const [base='.work',prefix='r59',...only]=process.argv.slice(2);
const folder=fs.realpathSync(base);
const all=cases(prefix);
const matrix=only.length===1&&only[0]==='--forge-matrix';
assert.ok(matrix||only.every(id=>all.some(c=>c.id===id)),'Unknown case name');
const todo=matrix?forgeMatrix(prefix):all.filter(c=>!only.length||only.includes(c.id));
const hash=file=>crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const mod='regionforge-1.20.1-0.5.9.jar', fixture='regionforgeprobe.jar';
const digest=hash(path.join(root,'build',mod));
const probe=hash(path.join(root,'build',fixture));
const dirs=new Map();
for(const test of todo) {
    const dir=fs.realpathSync(path.join(folder,test.fixture));
    assert.ok(fs.existsSync(path.join(dir,'.regionforge-test-only')),dir+' is not a test installation');
    assert.match(fs.readFileSync(path.join(dir,'eula.txt'),'utf8'),/^eula=true\s*$/mi);
    if(test.mode!=='baseline')assert.equal(hash(path.join(dir,'mods',mod)),digest,'Stale mod in '+dir);
    if(['v2-probe','v2-api','v2-scope','v2-noentity','v2-noblock','v2-machine','packet-guard','v2-immediate'].includes(test.fixture))assert.equal(hash(path.join(dir,'mods',fixture)),probe,'Stale fixture in '+dir);
    if(!dirs.has(test.fixture)){
        preflight(dir);
        if(matrix)checkFixture(dir,test.fixture,mod,fixture);
    }
    dirs.set(test.fixture,dir);
}
const logs=path.join(folder,'suite-'+prefix);
fs.mkdirSync(logs,{recursive:true});
class Interrupted extends Error {}
function run(test,script,args) {
    const fd=fs.openSync(path.join(logs,test.id+'-'+script+'.log'),'a+');
    try {
        const start=fs.fstatSync(fd).size;
        const result=spawnSync(process.execPath,[path.join(here,script+'.mjs'),dirs.get(test.fixture),...args],
            {stdio:['ignore',fd,fd],windowsHide:true});
        // A killed child, a launch failure or an abnormal Windows process
        // status also jeopardizes the next launch. Keep completed proofs for
        // a later restart. An ordinary failed assertion still allows the
        // remaining independent cases to run.
        if(result.error || result.signal || result.status==null ||
           (process.platform==='win32' && (result.status>>>0)>=0x40000000)) {
            throw new Interrupted(script+' '+(result.error?.message||result.signal||'exit '+result.status));
        }
        if(result.status!==0){
            const end=fs.fstatSync(fd).size;
            // Logs are append-only. Look at this invocation alone, even
            // when an earlier JVM on the same case ran out of memory.
            const offset=Math.max(start,end-8192);
            if(end>offset){
                const tail=Buffer.alloc(end-offset);
                const length=fs.readSync(fd,tail,0,tail.length,offset);
                if(/os::commit_memory|insufficient memory for the Java Runtime Environment|Native memory allocation .* failed|Could not reserve enough space for .*heap/i.test(tail.toString('utf8',0,length))){
                    throw new Interrupted(script+' JVM could not allocate memory');
                }
            }
        }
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
        assert.deepEqual(old.test,test,'Use a new prefix for changed test options');
        assert.equal(old.summary,hash(summary),'Result changed since pass');
        console.log('Previously passed',test.id);
        continue;
    }
    console.log('START',test.id,new Date().toISOString());
    try {
        assert.ok(!fs.existsSync(path.join(dir,test.world)),'Use a fresh profile for an existing world');
        preflight(dir);
        run(test,test.script,test.args);
        const result=JSON.parse(fs.readFileSync(summary,'utf8'));
        if(test.mode!=='baseline')assert.equal(typeof result.sha256==='string'?result.sha256:result.sha256[mod],digest);
        if(test.audit)run(test,'audit',[test.world,test.audit]);
        fs.writeFileSync(marker,JSON.stringify({digest,probe,summary:hash(summary),test})+'\n',{flag:'wx'});
        console.log('PASS',test.id);
    }catch(err){
        let interruption=err instanceof Interrupted?err:null;
        if(!interruption){
            try { preflight(dir); } catch (failure) { interruption=failure; }
        }
        if(interruption){
            console.error('INTERRUPTED',test.id,interruption.message);
            console.error('Check the unfinished test directory before resuming with this prefix.');
            process.exitCode=1;
            break;
        }
        console.error('FAIL',test.id,err.message);
        failed.push(test.id);
    }
}
if(failed.length){console.error('Failed:',failed.join(', '));process.exitCode=1;}
else if(!process.exitCode){
    if(matrix)finishMatrix(logs,todo,dirs,digest,probe);
    console.log('PASS',todo.length,'integration cases');
}

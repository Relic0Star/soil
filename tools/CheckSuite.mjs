// Run at the repository root. Simulated baseline children only.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {replaceTestPolicy,restoreTestPolicy,preflight} from '../test/integration/test-policy.mjs';
fs.mkdirSync('build',{recursive:true});
const dir=fs.mkdtempSync(path.resolve('build','suite-recovery-'));
const write=(f,s='')=>fs.writeFileSync(path.join(dir,f),s);
for (const d of ['build','test','test/integration','workspace','workspace/clean','workspace/clean/test-results'])fs.mkdirSync(path.join(dir,d));
for (const f of ['.regionforge-test-only','eula.txt'])write('workspace/clean/'+f,'eula=true\n');
const src=fs.readFileSync('test/integration/suite.mjs','utf8'),mod=src.match(/mod='([^']+)'/)[1];
write('build/'+mod);write('build/regionforgeprobe.jar');
write('test/integration/suite.mjs',src);
write('test/integration/forge-matrix.mjs',fs.readFileSync('test/integration/forge-matrix.mjs'));
write('test/integration/test-policy.mjs',fs.readFileSync('test/integration/test-policy.mjs'));
write('test/integration/cases.mjs',"export const cases=p=>['a','b','c'].map(id=>({id,fixture:'clean',mode:'baseline',script:'test',args:[p,id],world:'world-'+p+id,file:p+id}));");
write('test/integration/test.mjs',"import fs from 'node:fs';const [dest,p,id]=process.argv.slice(2);fs.appendFileSync('seen',id);if(id==='b'&&process.env.RF_TEST_STATUS){if(process.env.RF_TEST_STATUS==='oom'){console.error('There is insufficient memory for the Java Runtime Environment to continue.');process.exit(1)}process.exit(Number(process.env.RF_TEST_STATUS)|0)}fs.writeFileSync(dest+'/test-results/'+p+id+'.json','{}');");
const run=(label,value)=>{
    write('seen');
    const r=spawnSync(process.execPath,['test/integration/suite.mjs','workspace',label],{cwd:dir,encoding:'utf8',env:{...process.env,RF_TEST_STATUS:String(value)}});
    const seen=fs.readFileSync(path.join(dir,'seen'),'utf8');
    console.log(label,value,r.status,seen,r.stderr.split('\n')[0]);return [r.status,seen]
};
if(process.platform==='win32')for(const code of [1073807364,3221226091,3221225786]){
    const p='w'+code;
    assert.deepEqual(run(p,code),[1,'ab']);
    assert.deepEqual(run(p,''),[0,'bc']);
    assert.deepEqual(run(p,''),[0,'']);
}
assert.deepEqual(run('memory','oom'),[1,'ab']);
// A later, ordinary failure appended to the same log must not pick up
// the previous process's allocation diagnostic.
assert.deepEqual(run('memory',1),[1,'bc']);
assert.deepEqual(run('memory',''),[0,'b']);
assert.deepEqual(run('ordinary',1),[1,'abc']);
assert.deepEqual(run('ordinary',''),[0,'b']);
const old='workspace/suite-ordinary/a.pass.json',val=JSON.parse(fs.readFileSync(path.join(dir,old)));val.test.args.push('changed');write(old,JSON.stringify(val));
assert.deepEqual(run('ordinary',''),[1,'']);
const marked=path.join(dir,'workspace','clean'),props=path.join(marked,'config','regionforge.properties');
fs.mkdirSync(path.dirname(props));
for(const old of [null,Buffer.from('\ufeffenabled=false\r\n# 保护原文件\r\n')]){
    if(old)fs.writeFileSync(props,old);
    preflight(marked);
    const policy=['workers=2','parallel-dimensions=off'];
    replaceTestPolicy(marked,policy);
    assert.equal(fs.readFileSync(props,'utf8'),policy.join('\n')+'\n');
    assert.throws(()=>replaceTestPolicy(marked,['workers=3']));
    assert.throws(()=>preflight(marked));
    assert.deepEqual(run(old?'held1':'held2',''),[1,'']);
    fs.writeFileSync(props,'workers=8\n');
    assert.throws(()=>restoreTestPolicy(marked));
    assert.equal(fs.readFileSync(props,'utf8'),'workers=8\n');
    fs.writeFileSync(props,policy.join('\n')+'\n');
    restoreTestPolicy(marked);
    if(old)assert.deepEqual(fs.readFileSync(props),old);
    else assert.ok(!fs.existsSync(props));
    preflight(marked);
}
assert.throws(()=>replaceTestPolicy(dir,['workers=2']));
write('workspace/clean/ops.json','\0\0');
assert.throws(()=>preflight(marked));
assert.deepEqual(run('broken',''),[1,'']);
assert.deepEqual(fs.readFileSync(path.join(marked,'ops.json')),Buffer.alloc(2));
write('workspace/clean/ops.json','[]');
assert.deepEqual(run('broken',''),[0,'abc']);
console.log('PASS suite recovery, policy restore and broken fixture guards');

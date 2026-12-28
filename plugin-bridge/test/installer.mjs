// Check only throwaway directories. This test never starts a server or downloads a plugin.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import crypto from 'node:crypto';

const root=fileURLToPath(new URL('../',import.meta.url)),cache=path.join(root,'downloads');
const base=fs.mkdtempSync(path.join(root,'build','installer-check-'));
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const jar=path.join(root,'build','soil-plugins-installer.jar');
const digest=p=>crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex');
const libs=fs.readFileSync(path.join(root,'dependencies.lock'),'utf8').split(/\r?\n/).filter(s=>s.startsWith('runtime '))
    .map(s=>s.split(' ').slice(1,3));
const version='1.20.1-0.1.0';
const run=(dest,pattern,source=cache)=>{
    const result=spawnSync(java,['-jar',jar,dest,source],{timeout:30000,encoding:'utf8',windowsHide:true});
    if (result.error) throw result.error;
    if (pattern) {
        assert.notEqual(result.status,0);
        assert.match(result.stderr,pattern);
    } else assert.equal(result.status,0,result.stderr);
};
const layout=name=>{
    const dir=path.join(base,name);
    fs.mkdirSync(path.join(dir,'libraries/net/minecraftforge/forge/1.20.1-47.4.32'),{recursive:true});
    fs.mkdirSync(path.join(dir,'soil-libs'));
    fs.mkdirSync(path.join(dir,'mods'));
    fs.mkdirSync(path.join(dir,'plugins'));
    fs.writeFileSync(path.join(dir,'server.properties'),'online-mode=true\n');
    fs.writeFileSync(path.join(dir,'eula.txt'),'eula=false\n');
    fs.writeFileSync(path.join(dir,'plugins','keep.txt'),'unrelated');
    return dir;
};
run(base,/Expected an existing Forge/);
const clean=layout('new');
run(clean);
run(clean);
for (const [sha,name] of libs) assert.equal(digest(path.join(clean,'soil-libs',name)),sha);
assert.deepEqual(fs.readdirSync(path.join(clean,'mods')),['soil-plugins-'+version+'.jar']);
assert.equal(fs.readdirSync(path.join(clean,'soil-libs')).length,libs.length+1);
for (const [folder,name] of [['soil-libs','runtime'],['mods','plugins']]) {
    const artifact='soil-'+name+'-'+version+'.jar';
    assert.equal(digest(path.join(clean,folder,artifact)),digest(path.join(root,'build',artifact)));
}
for (const [f,value] of [['server.properties','online-mode=true\n'],['eula.txt','eula=false\n'],['plugins/keep.txt','unrelated']])
    assert.equal(fs.readFileSync(path.join(clean,f),'utf8'),value);
for (const [name,dir,file,reason] of [
    ['unknown','soil-libs','unrelated.JAR',/Unexpected JAR in soil-libs/],
    ['wrong','soil-libs',libs.at(-1)[1],/Checksum mismatch/],
    ['old','mods','soil-plugins-previous.jar',/older bridge/],
    ['collision','mods','soil-plugins-'+version+'.jar',/Checksum mismatch/]]) {
    const dest=layout(name),target=path.join(dest,dir,file);
    fs.writeFileSync(target,'do not replace');
    run(dest,reason);
    assert.equal(fs.readFileSync(target,'utf8'),'do not replace');
    assert.equal(fs.readdirSync(path.join(dest,'soil-libs')).length,dir==='soil-libs'?1:0);
    assert.equal(fs.readdirSync(path.join(dest,'mods')).length,dir==='mods'?1:0);
}
const offline=layout('missing-cache');
run(offline,/Checksum mismatch/,path.join(offline,'plugins'));
assert.deepEqual(fs.readdirSync(path.join(offline,'soil-libs')),[]);
assert.deepEqual(fs.readdirSync(path.join(offline,'mods')),[]);
console.log('PASS installer, '+libs.length+' pinned runtime dependencies, repeated install and six rejection cases');

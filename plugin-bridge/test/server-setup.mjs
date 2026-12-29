// Offline checks. Only pinned libraries are copied into a new disposable directory.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {createHash} from 'node:crypto';

const root=fileURLToPath(new URL('../../',import.meta.url));
const bridge=path.join(root,'plugin-bridge'),build=path.join(bridge,'build');
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const setup=path.join(build,'soil-server-setup.jar');
const [source,...rest]=process.argv.slice(2);
assert.ok(source&&!rest.length,'Provide the empty Forge server used for this build');
assert.ok(fs.statSync(setup).isFile(),'Build the core and bridge first');
const dest=fs.mkdtempSync(path.join(build,'server-only-空服 '));
const file=n=>path.join(dest,n);
const read=n=>fs.readFileSync(file(n),'utf8');
const put=(src,n)=>{
    const target=file(n);
    assert.ok(target.startsWith(dest+path.sep));
    fs.mkdirSync(path.dirname(target),{recursive:true});
    fs.copyFileSync(src,target,fs.constants.COPYFILE_EXCL);
};
const run=(args,code,pattern)=>{
    const result=spawnSync(java,['-jar',setup,...args],{cwd:dest,encoding:'utf8',windowsHide:true,timeout:30000});
    if(result.error)throw result.error;
    assert.equal(result.status,code,result.stdout+result.stderr);
    if(pattern)assert.match(result.stdout+result.stderr,pattern);
};
const core='regionforge-1.20.1-0.5.9.jar',version='1.20.1-0.1.5.jar';
const mod='soil-plugins-'+version,runtime='soil-runtime-'+version;
put(path.join(root,'server/eula.txt'),'eula.txt');
run(['--java17'],0);
run([],3,/aka.ms\/MinecraftEULA/);
run(['--forge-only'],3,/aka.ms\/MinecraftEULA/);
for(const option of ['--common','--essentials','--authme'])run([option],1,/Options/);
run(['--verify'],1,/Expected Forge/);
assert.deepEqual(fs.readdirSync(dest),['eula.txt']);
const library='libraries/net/minecraftforge/forge/1.20.1-47.4.32/';
for(const name of ['win_args.txt','unix_args.txt'])put(path.join(source,library,name),library+name);
const lock=fs.readFileSync(path.join(root,'tools/installer/runtime.tsv'),'utf8').split(/\r?\n/);
for(const row of lock.filter(l=>l&&!l.startsWith('#'))) {
    const name='libraries/'+row.split('\t')[2];
    put(path.join(source,name),name);
}
const parked='soil-libs/bridge/'+mod,active='mods/'+mod;
for(const [n,to] of [[core,'mods/'+core],[mod,parked],[runtime,'soil-libs/'+runtime]])
    put(path.join(n===core?path.join(root,'build'):build,n),to);
run(['--verify'],0,/Bridge inactive/);
assert.ok(!fs.existsSync(file('plugins')));
run(['--install'],0,/Bridge inactive/);
assert.deepEqual(fs.readdirSync(file('plugins')),[]);
assert.deepEqual(fs.readdirSync(file('mods')),[core]);
assert.deepEqual(fs.readdirSync(file('soil-libs')).sort(),['bridge',runtime]);
fs.writeFileSync(file('plugins/keep.txt'),'unchanged');
run(['--install'],0,/Bridge inactive/);
assert.ok(!fs.existsSync(file(active)));
put(path.join(build,'test-bukkit.jar'),'plugins/manual.jar');
run(['--verify'],1,/Missing library|not active/);
assert.ok(fs.existsSync(file(parked))&&!fs.existsSync(file(active)));
const deps=fs.readFileSync(path.join(bridge,'dependencies.lock'),'utf8').split(/\r?\n/).filter(l=>l.startsWith('runtime '));
assert.equal(deps.length,16);
for(const entry of deps) {
    const [,hash,name]=entry.split(' ');
    const src=path.join(bridge,'downloads',name);
    assert.equal(createHash('sha256').update(fs.readFileSync(src)).digest('hex'),hash);
    put(src,'soil-libs/'+name);
}
run(['--verify'],1,/not active/);
run(['--install'],0,/16 .*libraries/);
assert.ok(!fs.existsSync(file(parked))&&fs.existsSync(file(active)));
run(['--verify'],0,/16 .*libraries/);
assert.deepEqual(fs.readdirSync(file('plugins')).sort(),['keep.txt','manual.jar']);
fs.renameSync(file('plugins/manual.jar'),file('manual.jar'));
run(['--install'],0,/16 .*libraries/);
assert.equal(read('plugins/keep.txt'),'unchanged');
assert.match(read('eula.txt'),/^eula=false\r?$/m);
assert.ok(!fs.existsSync(file('world')));
for(const name of ['soil-libs/'+deps[0].split(' ')[2],'mods/'+core,'mods/'+mod,'soil-libs/'+runtime]) {
    const original=fs.readFileSync(file(name));
    fs.writeFileSync(file(name),'tampered');
    run(['--verify'],1,/Checksum mismatch/);
    run(['--install'],1,/Checksum mismatch/);
    assert.equal(read(name),'tampered');
    fs.writeFileSync(file(name),original);
}
const auth='AuthMe-5.7.0.jar';
put(path.join(bridge,'downloads',auth),'plugins/manual.jar');
run(['--verify'],1,/Missing.*AuthMe/);
const privateLock=fs.readFileSync(path.join(bridge,'runtime-resources/META-INF/soil-profiles/authme-5.7.0.lock'),'utf8');
for(const entry of privateLock.split(/\r?\n/).filter(l=>l.startsWith('runtime '))) {
    const name=entry.split(' ')[2];
    put(path.join(bridge,'downloads',name),'soil-libs/authme/'+name);
}
run(['--install'],0,/39 private AuthMe libraries/);
run(['--verify'],0,/39 private AuthMe libraries/);
fs.renameSync(file('plugins/manual.jar'),file('auth-removed.jar'));
run(['--install'],1,/AuthMe.*required/);
run(['--verify'],1,/AuthMe.*required/);
fs.renameSync(file('soil-libs/authme'),file('saved-auth'));
put(path.join(build,mod),parked);
run(['--verify'],1,/Duplicate bridge/);
fs.renameSync(file(parked),file('backup.jar'));
fs.writeFileSync(file('soil-libs/not-expected.jar'),'unexpected');
run(['--verify'],1,/Unexpected JAR/);
assert.deepEqual(fs.readdirSync(file('plugins')),['keep.txt']);
console.log('PASS server-only setup, EULA gate, offline verification, no plugin installs, preservation and tamper checks');

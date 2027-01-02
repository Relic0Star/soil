// Offline checks. Only pinned libraries are copied into a new disposable directory.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {createHash} from 'node:crypto';

const root=fileURLToPath(new URL('../../',import.meta.url));
const bridge=path.join(root,'plugin-bridge'),build=path.join(bridge,'build');
const home=process.env.JAVA17_HOME||process.env.JAVA_HOME;
const java=home?path.resolve(home,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const setup=path.join(build,'soil-server-setup.jar');

// Read only the named, pinned JARs. The test never enumerates or copies a
// fixture's plugin configuration, accounts, world or logs.
export function authmePlan(fixture) {
    const manifest=JSON.parse(fs.readFileSync(new URL('common-plugins.json',import.meta.url),'utf8'));
    const auth=manifest.find(e=>e.name==='AuthMe-5.7.0.jar');
    const lock=fs.readFileSync(path.join(bridge,'runtime-resources/META-INF/soil-profiles/authme-5.7.0.lock'),'utf8');
    const deps=lock.split(/\r?\n/).filter(l=>l.startsWith('runtime ')).map(line=>{
        const [,sha256,name]=line.split(' ');
        return {name,sha256};
    });
    assert.equal(deps.length,39);
    assert.equal(new Set(deps.map(d=>d.name)).size,39);
    return [auth,...deps].map(({name,sha256},index)=>{
        assert.match(name,/^[\w.+-]+\.jar$/);
        assert.match(sha256,/^[a-f0-9]{64}$/);
        const relative=fixture?(index===0?'plugins/':'soil-libs/authme/')+name:name;
        return {name,sha256,relative};
    });
}
export function checkedBytes({name,sha256},bytes) {
    assert.equal(createHash('sha256').update(bytes).digest('hex'),sha256,'Checksum mismatch for '+name);
    return bytes;
}
export function authmeInputs(folder) {
    const base=fs.realpathSync(folder);
    const read=name=>{
        const src=path.join(base,name);
        assert.ok(fs.lstatSync(src).isFile()&&fs.realpathSync(src)===src,'Expected regular file '+name);
        return fs.readFileSync(src);
    };
    const marker='.regionforge-test-only',fixture=fs.existsSync(path.join(base,marker));
    if(fixture)assert.equal(read(marker).toString().trim(),'Disposable test server.');
    return authmePlan(fixture).map(pin=>({name:pin.name,bytes:checkedBytes(pin,read(pin.relative))}));
}

if(process.argv[1]&&fs.existsSync(process.argv[1])&&fs.realpathSync(process.argv[1])===fileURLToPath(import.meta.url)){
const [source,authSource=path.join(bridge,'downloads'),...rest]=process.argv.slice(2);
assert.ok(source&&authSource.trim()&&!rest.length,'node plugin-bridge/test/server-setup.mjs <Forge> [AuthMe cache or test directory]');
assert.ok(fs.statSync(setup).isFile(),'Build the core and bridge first');
const [auth,...privateLibs]=authmeInputs(authSource);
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
fs.writeFileSync(file('plugins/manual.jar'),auth.bytes,{flag:'wx'});
run(['--verify'],1,/Missing.*AuthMe/);
fs.mkdirSync(file('soil-libs/authme'));
for(const {name,bytes} of privateLibs)fs.writeFileSync(file('soil-libs/authme/'+name),bytes,{flag:'wx'});
const authFolder='plugins/AuthMe',authFile=authFolder+'/config.yml';
run(['--verify'],0,/39 private AuthMe libraries/);
assert.ok(!fs.existsSync(file(authFolder)),'verification must not create plugin settings');
run(['--install'],0,/39 private AuthMe libraries/);
assert.equal(read(authFile),'DataSource:\n    caching: false\n');
const operatorChoice='# existing settings\nDataSource:\n    caching: true\n';
fs.writeFileSync(file(authFile),operatorChoice);
run(['--verify'],0,/39 private AuthMe libraries/);
run(['--install'],0,/39 private AuthMe libraries/);
assert.equal(read(authFile),operatorChoice);
fs.renameSync(file(authFile),file(authFolder+'/preserved.yml'));
run(['--install'],0,/39 private AuthMe libraries/);
assert.ok(!fs.existsSync(file(authFile)),'do not infer defaults for an existing data directory');
assert.equal(read(authFolder+'/preserved.yml'),operatorChoice);
fs.renameSync(file('plugins/manual.jar'),file('auth-removed.jar'));
run(['--install'],1,/AuthMe.*required/);
run(['--verify'],1,/AuthMe.*required/);
fs.renameSync(file('soil-libs/authme'),file('saved-auth'));
put(path.join(build,mod),parked);
run(['--verify'],1,/Duplicate bridge/);
fs.renameSync(file(parked),file('backup.jar'));
// The public ZIP still verifies its parked bridge and runtime after the last
// plugin is removed. Exercise the rollback described in SERVER-ONLY.txt.
fs.renameSync(file(active),file(parked));
fs.renameSync(file('plugins'),file('saved-plugins'));
run(['--verify'],0,/Bridge inactive/);
run(['--install'],0,/Bridge inactive/);
assert.deepEqual(fs.readdirSync(file('plugins')),[]);
assert.deepEqual(fs.readdirSync(file('mods')),[core]);
assert.equal(read('saved-plugins/keep.txt'),'unchanged');
assert.ok(fs.existsSync(file('soil-libs/'+runtime)) && fs.existsSync(file(parked)));
assert.match(read('eula.txt'),/^eula=false\r?$/m);
assert.ok(!fs.existsSync(file('world')));
fs.renameSync(file('saved-plugins/keep.txt'),file('plugins/keep.txt'));
fs.writeFileSync(file('soil-libs/not-expected.jar'),'unexpected');
run(['--verify'],1,/Unexpected JAR/);
assert.deepEqual(fs.readdirSync(file('plugins')),['keep.txt']);
console.log('PASS server-only setup, EULA gate, offline verification, no plugin installs, deactivation, preservation and tamper checks');
}

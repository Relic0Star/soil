// Negative startup checks for disposable fixtures only. Never run on a live installation.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';

const [input,label]=process.argv.slice(2);
assert.ok(input && /^[a-z0-9-]{1,24}$/.test(label||''));
const root=fs.realpathSync(input),file=p=>path.join(root,p),read=p=>fs.readFileSync(file(p),'utf8');
assert.equal(read('.regionforge-test-only').trim(),'Disposable test server.');
assert.match(read('eula.txt'),/^eula=true\s*$/m);
assert.match(read('server.properties'),/^server-ip=127\.0\.0\.1\r?$/m);
assert.match(read('server.properties'),/^online-mode=true\r?$/m);
assert.ok(fs.existsSync(file('mods/test-soilcheck.jar')));
const report=file('test-results/mapping-'+label);
fs.mkdirSync(file('test-results'),{recursive:true});
fs.mkdirSync(report);
const map='config/soil-permissions.properties';
function backup(p) {
    const s=fs.lstatSync(file(p),{throwIfNoEntry:false});
    if (!s) return null;
    assert(s.isFile()&&s.nlink===1);
    return fs.readFileSync(file(p));
}
const old=backup(map),original=backup('server.properties');
const props=fs.readFileSync(new URL('../../test/integration/server.properties',import.meta.url),'utf8');
for (const line of ['server-port=0','server-ip=127.0.0.1','level-name=world','online-mode=true'])
    assert.ok(props.replaceAll('\r','').split('\n').includes(line));
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const tests=[
    ['integer','soilcheck.limit=soilcheck.granted','Mapping shadows native node soilcheck.limit'],
    ['dynamic','soilcheck.dynamic=soilcheck.granted','Mapping shadows native node soilcheck.dynamic'],
    ['boolean','soilcheck.build=soilcheck.granted','Mapping shadows native node soilcheck.build'],
    ['reserved','soil.plugins=soilcheck.granted','Invalid or ambiguous permission mapping'],
    ['duplicate','soil.one=soilcheck.granted\nsoil.two=soilcheck.granted','Invalid or ambiguous permission mapping'],
    ['chain','soil.one=soil.two\nsoil.two=soilcheck.granted','Invalid or ambiguous permission mapping']
];
const jars=()=>Object.fromEntries(fs.readdirSync(file('mods')).filter(n=>n.endsWith('.jar')).sort()
    .map(n=>[n,crypto.createHash('sha256').update(fs.readFileSync(file('mods/'+n))).digest('hex')]));
const sha256=jars(),rejected=[];
try {
    for (const [name,config,expected] of tests) {
        const world='soil-invalid-'+label+'-'+name;
        assert.ok(!fs.existsSync(file(world)),'choose a fresh label');
        fs.writeFileSync(file('server.properties'),props.replace('level-name=world','level-name='+world));
        fs.writeFileSync(file(map),config+'\n');
        const log=path.join(report,name+'.log'),fd=fs.openSync(log,'wx');
        let result;
        try {
            result=spawnSync(java,['-Xms256m','-Xmx1600m','-XX:ActiveProcessorCount=3','-Dfile.encoding=UTF-8',
                '-Duser.language=en','@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+
                (process.platform==='win32'?'win_args.txt':'unix_args.txt'),'nogui'],
                {cwd:root,windowsHide:true,input:'stop\n',stdio:['pipe',fd,fd],timeout:100000});
        } finally { fs.closeSync(fd); }
        if (result.error) throw result.error;
        assert(!result.signal);
        const text=fs.readFileSync(log,'utf8');
        assert.ok(text.includes(expected),name+' wrong rejection reason');
        // Vanilla prints "Done" before Forge initializes PermissionAPI. Require
        // a startup failure and shutdown, and forbid both ServerStarted markers.
        assert.match(text,/Encountered an unexpected exception|Failed to start the minecraft server/);
        assert.match(text,/Stopping server/);
        assert.ok(!/Soil plugins .+ enabled=|WITNESS discovered plugin channel|WITNESS join /.test(text),
            name+' reached ServerStarted or admitted a player');
        assert.deepEqual(jars(),sha256);
        rejected.push(name);
        console.log('Rejected',name);
    }
} finally {
    fs.writeFileSync(file('server.properties'),original);
    if (old!==null) fs.writeFileSync(file(map),old);
    else if (fs.existsSync(file(map))) fs.unlinkSync(file(map));
}
assert.deepEqual(backup('server.properties'),original);
assert.deepEqual(backup(map),old);
fs.writeFileSync(path.join(report,'summary.json'),JSON.stringify({rejected,sha256},null,2)+'\n',{flag:'wx'});
console.log('PASS',rejected.length,'invalid mappings rejected before login, original configuration restored');

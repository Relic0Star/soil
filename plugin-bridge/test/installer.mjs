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
const version='1.20.1-0.1.2';
const run=(dest,pattern,source=cache,auth=false)=>{
    const result=spawnSync(java,['-jar',jar,...(auth?[auth===true?'--authme':auth]:[]),dest,source],{timeout:30000,encoding:'utf8',windowsHide:true});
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

if(process.argv.includes('--authme')) {
    const manifest=JSON.parse(fs.readFileSync(new URL('common-plugins.json',import.meta.url)));
    const versions=['5.7.0','6.1.0-Spigot-Legacy'];
    const original=(target,version)=>{
        const spec=manifest.find(entry=>entry.name==='AuthMe-'+version+'.jar');
        const from=path.join(cache,spec.name);
        assert.equal(digest(from),spec.sha256);
        const to=path.join(target,'plugins',spec.name);
        fs.copyFileSync(from,to,fs.constants.COPYFILE_EXCL);
        return to;
    };
    const installed=new Map();
    for(const v of versions) {
        const auth=layout('auth-'+v);
        installed.set(v,auth);
        const plugin=original(auth,v),before=digest(plugin);
        const lock=path.join(root,'runtime-resources/META-INF/soil-profiles','authme-'+v.toLowerCase()+'.lock');
        const expected=Object.fromEntries(fs.readFileSync(lock,'utf8').split(/\r?\n/)
            .filter(l=>l.startsWith('runtime ')).map(l=>l.split(' ').slice(1,3).reverse()));
        assert.equal(Object.keys(expected).length,v==='5.7.0'?39:34);
        run(auth,null,cache,true);
        run(auth,null,cache,true);
        const dir=path.join(auth,'soil-libs/authme');
        assert.deepEqual(Object.fromEntries(fs.readdirSync(dir).map(n=>[n,digest(path.join(dir,n))])),expected);
        assert.equal(digest(plugin),before);
        assert.equal(fs.readFileSync(path.join(auth,'eula.txt'),'utf8'),'eula=false\n');
        assert.equal(fs.readFileSync(path.join(auth,'server.properties'),'utf8'),'online-mode=true\n');
        assert.equal(fs.readdirSync(path.join(auth,'soil-libs')).length,libs.length+2);
        console.log('PASS AuthMe',v,Object.keys(expected).length,'private dependencies, repeated offline install');
    }
    const auth=installed.get(versions[0]),dir=path.join(auth,'soil-libs/authme');
    const before=fs.readdirSync(dir);
    fs.writeFileSync(path.join(dir,'other.JAR'),'unrelated');
    run(auth,/Unexpected JAR in soil-libs/,cache,true);
    fs.unlinkSync(path.join(dir,'other.JAR'));
    const damaged=path.join(dir,before.at(-1));
    fs.writeFileSync(damaged,'changed');
    run(auth,/Checksum mismatch/,cache,true);
    assert.equal(fs.readFileSync(damaged,'utf8'),'changed');
    const mismatch=installed.get(versions[1]);
    fs.unlinkSync(path.join(mismatch,'plugins','AuthMe-'+versions[1]+'.jar'));
    original(mismatch,versions[0]);
    run(mismatch,/Unexpected JAR in soil-libs|Checksum mismatch/,cache,true);
    for(const variant of ['missing','altered','duplicate','missing-cache']) {
        const dir=layout('auth-'+variant);
        let expect=/Put a supported original AuthMe JAR/;
        if(variant==='altered')fs.writeFileSync(path.join(dir,'plugins','AuthMe.jar'),'not an original');
        if(variant==='duplicate') {
            for(const v of versions)original(dir,v);
            expect=/Install only one AuthMe JAR/;
        }
        if(variant==='missing-cache') { original(dir,versions[0]);expect=/Checksum mismatch/; }
        run(dir,expect,variant==='missing-cache'?path.join(dir,'plugins'):cache,true);
        assert.deepEqual(fs.readdirSync(path.join(dir,'soil-libs')),[]);
        assert.deepEqual(fs.readdirSync(path.join(dir,'mods')),[]);
    }
    console.log('PASS AuthMe installer seven rejection cases');
    const publicPlugins=fs.readFileSync(path.join(root,'public-plugins.lock'),'utf8').split(/\r?\n/)
        .filter(l=>l.startsWith('runtime ')).map(l=>l.split(' '));
    const all=[...manifest,...JSON.parse(fs.readFileSync(new URL('plugins.json',import.meta.url)))];
    assert.equal(publicPlugins.length,8);
    for(const [,sha,name,url] of publicPlugins)
        assert.deepEqual(all.find(p=>p.name===name),{name,url,sha256:sha});
    const starter=layout('插件 升级');
    const preserved=['Essentials/config.yml','LuckPerms/config.yml','AuthMe/authme.db','CMILib/config.yml'];
    const folder=path.join(starter,'plugins');
    for(const file of preserved) {
        fs.mkdirSync(path.dirname(path.join(folder,file)));
        fs.writeFileSync(path.join(folder,file),'preserve '+file);
    }
    for(const flag of ['--essentials','--common']) {
        run(starter,null,cache,flag);
        run(starter,null,cache,flag);
        const set=publicPlugins.filter(([, ,name])=>flag==='--common'||!/^(AuthMe-|CMILib)/.test(name));
        assert.deepEqual(fs.readdirSync(folder).sort(),
            [...set.map(e=>e[2]),...preserved.map(f=>path.dirname(f)),'keep.txt'].sort());
        for(const file of preserved)assert.equal(fs.readFileSync(path.join(folder,file),'utf8'),'preserve '+file);
        for(const [,sha,name] of set)assert.equal(digest(path.join(folder,name)),sha);
        assert.equal(fs.existsSync(path.join(starter,'soil-libs/authme')),flag==='--common');
        assert.equal(fs.readFileSync(path.join(starter,'eula.txt'),'utf8'),'eula=false\n');
        assert.equal(fs.readFileSync(path.join(starter,'server.properties'),'utf8'),'online-mode=true\n');
    }
    const conflict=layout('conflict');
    const lp=all.find(e=>e.name.startsWith('LuckPerms-Forge-'));
    assert.equal(digest(path.join(cache,lp.name)),lp.sha256);
    fs.copyFileSync(path.join(cache,lp.name),path.join(conflict,'mods','renamed.jar'));
    run(conflict,/LuckPerms Forge detected/,cache,'--common');
    assert.deepEqual(fs.readdirSync(path.join(conflict,'plugins')),['keep.txt']);
    for(const kind of ['unrelated','changed','cache']) {
        const test=layout('preset-'+kind);
        const target=path.join(test,'plugins',kind==='changed'?'Vault.jar':'unrelated.jar');
        if(kind!=='cache') fs.writeFileSync(target,'preserve');
        run(test,kind==='unrelated'?/Unexpected JAR in plugins/:/Checksum mismatch/,
            kind==='cache'?path.join(test,'plugins'):cache,'--common');
        if(kind!=='cache')assert.equal(fs.readFileSync(target,'utf8'),'preserve');
        assert.deepEqual(fs.readdirSync(path.join(test,'soil-libs')),[]);
        assert.deepEqual(fs.readdirSync(path.join(test,'mods')),[]);
    }
    console.log('PASS six and eight public plugin installs, Unicode path, repeat, upgrade, data preservation and four preset rejections');
}

// From the repository root, after preparing the locked developer dependencies:
// node plugin-bridge/test/cache-visibility/check.mjs <Forge server directory>
// Only the two Guava runtime JARs are read from Forge. No server is launched.
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const here=path.dirname(fileURLToPath(import.meta.url));
const bridge=path.resolve(here,'../..'), repo=path.dirname(bridge);
const home=process.env.JAVA17_HOME||process.env.JAVA_HOME;
assert.ok(home,'Set JAVA17_HOME or JAVA_HOME to a Java 17 JDK');
assert.ok(process.argv.length===3&&process.argv[2].trim(),'Expected a clean Forge server directory');
const libraries=path.join(fs.realpathSync(process.argv[2]),'libraries');
const downloads=path.join(bridge,'downloads');
const profiles=path.join(bridge,'runtime-resources/META-INF/soil-profiles');
const read=file=>fs.readFileSync(file,'utf8');
const rows=file=>read(file).split(/\r?\n/).filter(l=>l&&!l.startsWith('#'));
const entries=file=>rows(file).map(line=>line.split(/\s+/));
function one(list,match,label) {
    const selected=list.filter(match);
    assert.equal(selected.length,1,'Expected one locked '+label);
    return selected[0];
}

function checked(root,name,hash,bytes) {
    assert.match(hash,/^[0-9a-f]{64}$/);
    assert.match(name,/^[A-Za-z0-9_.+-]+(?:\/[A-Za-z0-9_.+-]+)*\.jar$/);
    const file=path.resolve(root,name);
    assert.ok(file.startsWith(root+path.sep)&&!file.includes(path.delimiter),name);
    assert.equal(fs.realpathSync(file),file,name);
    const st=fs.statSync(file);
    assert.ok(st.isFile(),name);
    if(bytes!==undefined)assert.equal(st.size,Number(bytes),name);
    assert.equal(createHash('sha256').update(fs.readFileSync(file)).digest('hex'),hash,name);
    return file;
}

const runtime=entries(path.join(repo,'tools/installer/runtime.tsv'));
const common=['guava-31.1-jre.jar','failureaccess-1.0.1.jar'].map(name=>{
    const [hash,size,rel]=one(runtime,([,,p])=>p.endsWith('/'+name),name);
    return checked(libraries,rel,hash,size);
});
const [,apiHash,api]=one(entries(path.join(bridge,'dependencies.lock')),
    ([scope,,name])=>scope==='test'&&name.startsWith('spigot-api-'),'Spigot API');
common.push(checked(downloads,api,apiHash));

const plugins=JSON.parse(read(path.join(bridge,'test/common-plugins.json')));
const pins=rows(path.join(profiles,'authme.properties'));
const builds=['AuthMe-5.7.0.jar','AuthMe-6.1.0-Spigot-Legacy.jar'].map(name=>{
    const {sha256}=one(plugins,p=>p.name===name,name);
    const lock=name.toLowerCase().replace(/\.jar$/,'.lock');
    assert.ok(pins.includes(sha256+'='+lock),name);
    const deps=entries(path.join(profiles,lock));
    const cp=[checked(downloads,name,sha256),...common];
    for(const prefix of ['configme-','javax.inject-','datasourcecolumns-','slf4j-api-']) {
        const [,hash,file]=one(deps,([scope,,n])=>scope==='runtime'&&n.startsWith(prefix),prefix);
        cp.push(checked(downloads,file,hash));
    }
    return {name,cp};
});

const base=path.join(repo,'.work');
fs.mkdirSync(base,{recursive:true});
assert.equal(fs.realpathSync(base),base);
assert.ok(!base.includes(path.delimiter),'Invalid classpath separator in repository path');
const run=(name,args,dir)=>execFileSync(path.join(home,'bin',name+(process.platform==='win32'?'.exe':'')),
    args,{cwd:dir,windowsHide:true,timeout:15000,killSignal:'SIGKILL',stdio:'inherit'});
for(const {name,cp} of builds) {
    const dir=fs.mkdtempSync(path.join(base,'authme-cache-'));
    try {
        console.log(name);
        const opts=['-XX:-UsePerfData','-XX:ActiveProcessorCount=2','-Xmx96m',
            '-Djava.io.tmpdir='+dir,'-Duser.home='+dir];
        run('javac',[...opts.map(o=>'-J'+o),'-proc:none','--release','17','-encoding','UTF-8',
            '-classpath',cp.join(path.delimiter),'-d',dir,path.join(here,'CacheProof.java')],dir);
        run('java',[...opts,'-classpath',[dir,...cp].join(path.delimiter),'CacheProof'],dir);
    } finally {
        assert.equal(fs.realpathSync(dir),dir);
        assert.equal(path.dirname(dir),base);
        fs.rmSync(path.join(dir,'CacheProof.class'),{force:true});
        fs.rmdirSync(dir);
    }
}

// Standalone read compatibility fixtures, never included in the server package.
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {lab,nums} from '../integration/lab.mjs';
import {verifyReadFixtures,readConfig as config,readModes} from './proof.mjs';

const here=path.dirname(fileURLToPath(import.meta.url)),repo=path.resolve(here,'../..');
const modes={control:[],supplier:['SupplierHook'],storage:['StorageHook']};
const core='regionforge-1.20.1-0.5.9.jar', probe='soilreadcompat.jar';
assert.deepEqual(Object.keys(modes),readModes);
const read=file=>fs.readFileSync(file,'utf8');
const sha=file=>createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const save=(file,data)=>fs.writeFileSync(file,JSON.stringify(data,null,2)+'\n',{flag:'wx'});
const call=(cmd,args)=>execFileSync(cmd,args,{stdio:'inherit',windowsHide:true});
const jdk=name=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')):name;

function classpath(base,game){
    const libs=path.join(fs.realpathSync(base),'libraries');
    const rows=read(path.join(repo,'tools/installer/runtime.tsv')).trim().split(/\r?\n/);
    const jars=rows.filter(l=>!l.startsWith('#')).map(l=>l.split('\t')).filter(([, ,name])=>
        /^org\/(ow2\/asm\/(?:asm|asm-tree)\/9\.9\.1|spongepowered\/mixin\/0\.8\.5)\//.test(name)||
        game&&(/^(net\/minecraftforge\/(forge|eventbus|javafmllanguage|fmlcore|fmlloader|forgespi)|com\/mojang\/(brigadier|datafixerupper)|com\/google\/guava\/guava|org\/slf4j\/slf4j-api)\//.test(name)||
            /^net\/minecraft\/server\/.*-srg\.jar$/.test(name)));
    const cp=jars.map(([hash,size,name])=>{
        const file=path.join(libs,name);
        assert.equal(fs.statSync(file).size,+size,name);
        assert.equal(sha(file),hash,name);
        return file;
    });
    if(game){
        const patched=cp.findIndex(p=>p.endsWith('forge-1.20.1-47.4.32-server.jar'));
        assert.ok(patched>=0);
        cp.unshift(...cp.splice(patched,1));
    }else assert.equal(cp.length,3);
    return cp.join(path.delimiter);
}

function compile(dir,cp,files){
    call(jdk('javac'),['-proc:none','--release','17','-g:none','-encoding','UTF-8','-cp',cp,'-d',dir,...files]);
}

function policy(base,artifact=path.join(repo,'build/classes')){
    const temp=fs.realpathSync(os.tmpdir()),dir=fs.mkdtempSync(path.join(temp,'soil-read-check-'));
    try{
        const cp=fs.realpathSync(artifact)+path.delimiter+classpath(base,false);
        compile(dir,cp,[path.join(here,'ReadPolicyCheck.java')]);
        const result=execFileSync(jdk('java'),['-Dregionforge.bypass=true','-cp',dir+path.delimiter+cp,
            'ReadPolicyCheck',path.join(repo,'build/local-srg.jar')],{encoding:'utf8',windowsHide:true});
        console.log(result.trim().split(/\r?\n/).at(-1));
    }finally{
        assert.equal(path.dirname(fs.realpathSync(dir)),temp);
        fs.rmSync(dir,{recursive:true,force:true});
    }
}

function build(base){
    const work=path.join(repo,'.work');
    fs.mkdirSync(work,{recursive:true});
    const root=fs.mkdtempSync(path.join(work,'read-compat-')), classes=path.join(root,'classes');
    fs.mkdirSync(classes);
    const pkg='dev/soil/readcompat/', resources=path.join(here,'resources');
    const source=name=>path.join(here,'java',pkg,name+'.java');
    compile(classes,classpath(base,true),[source('ReadCompat'),source('mixin/WriteWitness'),
        source('mixin/SupplierHook'),source('mixin/StorageHook')]);
    for(const [mode,extra] of Object.entries(modes)){
        const dir=path.join(root,'jars',mode), mixins=['WriteWitness',...extra];
        fs.mkdirSync(dir,{recursive:true});
        save(path.join(dir,'soilreadcompat.mixins.json'),{required:true,minVersion:'0.8.5',package:'dev.soil.readcompat.mixin',
            compatibilityLevel:'JAVA_17',server:mixins,injectors:{defaultRequire:1}});
        call(jdk('jar'),['--create','--file',path.join(dir,probe),'--date','2025-01-01T00:00:00Z',
            '--manifest',path.join(resources,'MANIFEST.MF'),'-C',resources,'META-INF','-C',dir,'soilreadcompat.mixins.json',
            '-C',classes,pkg+'ReadCompat.class',...mixins.flatMap(m=>['-C',classes,pkg+'mixin/'+m+'.class'])]);
    }
    console.log('Built test JARs in',root);
    return root;
}

function prepare(base){
    const root=build(base),hashes={};
    for(const mode of Object.keys(modes)){
        const dir=path.join(root,mode), file=p=>path.join(dir,p);
        call(process.execPath,[path.resolve(here,'../integration/prepare.mjs'),fs.realpathSync(base),dir,'auto']);
        assert.equal(read(file('.regionforge-test-only')).trim(),'Disposable test server.');
        assert.match(read(file('eula.txt')),/^eula=false\s*$/mi);
        fs.copyFileSync(path.join(root,'jars',mode,probe),file('mods/'+probe),fs.constants.COPYFILE_EXCL);
        fs.writeFileSync(file('.soil-read-compat'),mode+'\n',{flag:'wx'});
        fs.writeFileSync(file('config/regionforge.properties'),config,{flag:'wx'});
        hashes[mode]={[core]:sha(file('mods/'+core)),[probe]:sha(file('mods/'+probe))};
        assert.equal(hashes[mode][core],hashes.control[core],'Core changed during fixture preparation');
    }
    save(path.join(root,'read-fixtures.json'),hashes);
    console.log('Prepared three disposable servers with eula=false in',root);
}

async function run(folder,which='all'){
    const root=fs.realpathSync(folder),hashes=JSON.parse(read(path.join(root,'read-fixtures.json')));
    const selected=which==='all'?Object.keys(modes):[which];
    for(const mode of selected){
        assert.ok(Object.hasOwn(modes,mode));
        const dir=path.join(root,mode),file=p=>path.join(dir,p);
        assert.equal(fs.realpathSync(dir),dir);
        assert.equal(read(file('.regionforge-test-only')).trim(),'Disposable test server.');
        assert.equal(read(file('.soil-read-compat')).trim(),mode);
        assert.equal(read(file('config/regionforge.properties')),config);
        assert.match(read(file('eula.txt')),/^eula=true\s*$/mi);
        assert.deepEqual(fs.readdirSync(file('mods')).sort(),[core,probe]);
        for(const name of [core,probe])assert.equal(sha(file('mods/'+name)),hashes[mode][name]);
        for(const reserved of ['rf-read-'+mode,'test-results'])assert.ok(!fs.existsSync(file(reserved)),'Use a fresh fixture');
    }
    for(const mode of selected){
        const {session,save:finish}=lab(path.join(root,mode),mode,mode,'read');
        const control=mode==='control';
        for(let n=0;n<2;n++)await session(async ({batch,wait,text})=>{
            await wait('RF_READ_RESULT ',0,30000);
            const line=text().match(/RF_READ_RESULT mode=(\w+) raw=(\w+) result=(\w+) writes=(\d+) hooks=(\d+) wrongThread=(\d+)/);
            assert.ok(line,'Missing read witness');
            console.log('session',n,line[0]);
            assert.deepEqual(line.slice(1),[mode,'original',control?'original':mode,'1',control?'0':'1','0']);
            const status=await batch('regionforge status');
            assert.match(status,/compatProfile=strict\b/);
            assert.match(status,/liveGuard=unreviewed-mods\b/);
            assert.match(status,/independent=true\b/);
            assert.match(status,control?/\bparallelReads=true\b/:/\bparallelReads=false\b/);
            assert.equal(text().includes('Custom I/O read task detected.'),mode==='supplier');
            assert.equal(text().includes('Custom region storage read detected.'),mode==='storage');
            const stats=nums(status);
            assert.equal(stats.decodeErrors,0);
            if(control)assert.ok(stats.chunkDecodes>0,'Unchanged reads must still use the decoder');
            else assert.equal(stats.chunkDecodes,0,'Custom reads must retain the original supplier');
            return {raw:line[2],result:line[3],...nums(line[0]),parallelReads:control,
                chunkDecodes:stats.chunkDecodes,decodeErrors:stats.decodeErrors};
        });
        finish();
    }
}

function results(folder) {
    const suite=path.join(repo,'docs/results/v0.5.9'),output=path.join(suite,'reads-modified.json');
    const json=(dir,name)=>JSON.parse(read(path.join(dir,name)));
    if (folder) {
        const root=fs.realpathSync(folder),expected=json(root,'read-fixtures.json');
        const rows=readModes.map(mode=>{
            const dir=path.join(root,mode);
            const row=json(dir,'test-results/rf-read-'+mode+'.json');
            assert.deepEqual(row.sha256,expected[mode]);
            for(const name of [core,probe])
                assert.equal(sha(path.join(dir,'mods',name)),row.sha256[name]);
            return row;
        });
        verifyReadFixtures(rows,sha(path.join(repo,'build',core)));
        save(output,rows);
    } else {
        verifyReadFixtures(JSON.parse(read(output)),json(suite,'index.json').modSha256);
    }
    console.log('PASS read compatibility, control and two modified paths, first start and restart');
}

const [cmd,...args]=process.argv.slice(2);
if(cmd==='policy'&&[1,2].includes(args.length))policy(...args);
else if(cmd==='build'&&args.length===1)build(...args);
else if(cmd==='prepare'&&args.length===1)prepare(...args);
else if(cmd==='run'&&[1,2].includes(args.length))await run(...args);
else if(cmd==='record'&&args.length===1)results(...args);
else if(cmd==='check'&&args.length===0)results();
else throw Error('Use record <suite> | check | policy <Forge> [classes/JAR] | build <Forge> | prepare <Forge> | run <suite> [control|supplier|storage|all]');

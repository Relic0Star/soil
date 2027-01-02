// Optional offline control for a competing Forge redirect. Never part of the release build.
import assert from 'node:assert/strict';
import {verifyDrops} from '../integration/drop-proof.mjs';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const here=path.dirname(fileURLToPath(import.meta.url)), repo=path.resolve(here,'../..');
const jarName='soildropcompat.jar', mode='drop-conflict', marker='.soil-drop-compat.json';
const policy=['trusted-mods=','reviewed-mods.entities=regionforgeprobe,soildropcompat','workers=4','min-entities=4'];
const mods=['regionforge-1.20.1-0.5.9.jar','regionforgeprobe.jar',jarName];
const sha=file=>createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const json=file=>JSON.parse(fs.readFileSync(file,'utf8'));
const write=(file,data)=>fs.writeFileSync(file,JSON.stringify(data,null,2)+'\n',{flag:'wx'});
const jdk=name=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')):name;
const call=(cmd,args)=>execFileSync(cmd,args,{stdio:'inherit',windowsHide:true});
const integration=(script,...args)=>call(process.execPath,[path.resolve(here,'../integration',script+'.mjs'),...args]);

function build(base){
    // Compile straight against the pinned patched SRG classes. Only stable Forge
    // API calls are made from Java. The Mixin target uses the runtime SRG name.
    const libs=path.join(fs.realpathSync(base),'libraries');
    const lock=fs.readFileSync(path.join(repo,'tools/installer/runtime.tsv'),'utf8').trim().split(/\r?\n/);
    const jars=lock.filter(l=>!l.startsWith('#')).map(l=>l.split('\t')).filter(([, ,name])=>
        /^net\/minecraftforge\/(forge|eventbus|javafmllanguage|fmlcore|fmlloader|forgespi)\//.test(name)||
        /^(org\/spongepowered\/mixin|com\/mojang\/(brigadier|datafixerupper)|com\/google\/guava\/guava)\//.test(name)||
        /^net\/minecraft\/server\/.*-srg\.jar$/.test(name));
    const cp=jars.map(([digest,size,name])=>{
        const file=path.join(libs,name);
        assert.equal(fs.statSync(file).size,+size,name);
        assert.equal(sha(file),digest,name);
        return file;
    });
    const patched=cp.findIndex(p=>p.endsWith('forge-1.20.1-47.4.32-server.jar'));
    assert.ok(patched>=0);
    cp.unshift(...cp.splice(patched,1));
    const work=path.join(repo,'.work');
    fs.mkdirSync(work,{recursive:true});
    const out=fs.mkdtempSync(path.join(work,'drop-compat-')), classes=path.join(out,'classes');
    const src=path.join(here,'java/dev/soil/dropcompat'), res=path.join(here,'resources');
    const file=path.join(out,jarName);
    fs.mkdirSync(classes);
    call(jdk('javac'),['-proc:none','--release','17','-g:none','-encoding','UTF-8','-classpath',cp.join(path.delimiter),
        '-d',classes,path.join(src,'DropCompat.java'),path.join(src,'mixin/FrictionOverrideMixin.java')]);
    call(jdk('jar'),['--create','--file',file,'--date','2025-01-01T00:00:00Z','--manifest',path.join(res,'MANIFEST.MF'),
        '-C',classes,'.','-C',res,'META-INF','-C',res,'soildropcompat.mixins.json']);
    const entries=execFileSync(jdk('jar'),['--list','--file',file],{encoding:'utf8',windowsHide:true});
    assert.deepEqual(entries.trim().split(/\r?\n/).filter(n=>!n.endsWith('/')).sort(),[
        'META-INF/MANIFEST.MF','META-INF/mods.toml','dev/soil/dropcompat/DropCompat.class',
        'dev/soil/dropcompat/mixin/FrictionOverrideMixin.class','soildropcompat.mixins.json']);
    const digest=sha(file);
    write(file+'.json',{sha256:digest});
    console.log(file,'\nSHA256',digest);
}

function hashes(root){
    const dir=path.join(root,'mods');
    assert.deepEqual(fs.readdirSync(dir).filter(n=>n.endsWith('.jar')).sort(),mods);
    return Object.fromEntries(mods.map(name=>[name,sha(path.join(dir,name))]));
}

function prepare(base,output,file){
    const root=path.resolve(output), jar=fs.realpathSync(file);
    assert.equal(path.basename(jar),jarName);
    assert.equal(sha(jar),json(jar+'.json').sha256);
    assert.ok(!fs.existsSync(root),'Use a new test folder');
    integration('prepare',fs.realpathSync(base),root,'probe');
    assert.match(fs.readFileSync(path.join(root,'eula.txt'),'utf8'),/^eula=false\s*$/mi);
    fs.copyFileSync(jar,path.join(root,'mods',jarName),fs.constants.COPYFILE_EXCL);
    fs.writeFileSync(path.join(root,'config/regionforge.properties'),policy.join('\n')+'\n');
    write(path.join(root,marker),{sha256:hashes(root)});
}

async function run(folder,profile){
    const root=fs.realpathSync(folder), world='rf-live-'+profile;
    assert.match(profile,/^[a-z0-9-]+$/);
    assert.equal(fs.readFileSync(path.join(root,'.regionforge-test-only'),'utf8').trim(),'Disposable test server.');
    const expected=json(path.join(root,marker)).sha256;
    assert.deepEqual(hashes(root),expected);
    assert.deepEqual(fs.readFileSync(path.join(root,'config/regionforge.properties'),'utf8').trim().split(/\r?\n/),policy);
    const result=path.join(root,'test-results',world);
    for(const suffix of ['.json','.log','-1.log','-anvil.json','-drop-compat.json'])
        assert.ok(!fs.existsSync(result+suffix),'Use a new test profile');
    const {openTestSave}=await import('../integration/anvil.mjs'); // Resolve the NBT reader before launching.
    integration('live',root,profile,mode);
    integration('audit',root,world,'live');
    const report=json(result+'.json'), audit=json(result+'-anvil.json');
    assert.equal(report.mode,mode);
    assert.equal(report.world,world);
    assert.deepEqual(report.sha256,expected);
    assert.deepEqual(report.policy,policy);
    assert.equal(report.runs.length,2);
    assert.ok(audit.passed&&audit.apples===64&&audit.unique===128);
    const runs=report.runs.map(({first,last},n)=>{
        const log=fs.readFileSync(result+(n?'-1':'')+'.log','utf8');
        assert.equal((log.match(/Item movement hooks unavailable\. Keeping item ticks on the level owner\./g)||[]).length,1);
        assert.equal((log.match(/RF_DROP_OVERRIDE_ACTIVE/g)||[]).length,1);
        const matches=[...log.matchAll(/RF_DROP_OVERRIDE_RESULT updates=(\d+) friction=(\d+) wrongOwner=(\d+)/g)];
        assert.equal(matches.length,1);
        const [updates,friction,wrongOwner]=matches[0].slice(1).map(Number);
        // The competing mod observes a superset of the rflive interval.
        assert.ok(updates>=first.elapsed*(32+4+1)&&friction>=first.frictionCalls&&friction>0);
        assert.equal(wrongOwner,0);
        for(const key of ['itemTicks','mergeSearches','mergeScans','mergedItems']){
            assert.equal(first[key],0,key);
            assert.equal(last[key],0,key);
        }
        return {updates,friction,wrongOwner,...verifyDrops(first,n===0,false,true),
            animals:first.animals,overlap:first.overlap,animalTicks:first.animalTicks,entityPeak:first.entityPeak};
    });
    // The regular live audit covers floor apples and animals. Include the five
    // extra test drops in a separate, whole-save UUID and item census.
    const ids=new Set(), basins=new Set();
    let custom=0;
    for(const chunk of openTestSave(root,world).entityChunks())for(const e of chunk.Entities){
        assert.ok(!(e.Tags??[]).includes('rf_rider'),'transient passenger persisted');
        const tags=(e.Tags??[]).filter(t=>['rf_live','rf_item','rf_basin','rf_mod_drop'].includes(t));
        if(!tags.length)continue;
        assert.equal(tags.length,1);
        const id=JSON.stringify(e.UUID);
        assert.ok(id&&!ids.has(id));
        ids.add(id);
        if(tags[0]==='rf_item')assert.equal(e.Item.Count,2);
        if(tags[0]!=='rf_basin'&&tags[0]!=='rf_mod_drop')continue;
        assert.equal(e.id,'minecraft:item');
        assert.equal(e.Item.Count,1);
        if(tags[0]==='rf_basin'){
            assert.equal(e.Item.id,'minecraft:apple');
            basins.add([Math.sign(e.Pos[0]),Math.sign(e.Pos[2])].join(','));
        }else{
            assert.equal(e.Item.id,'regionforgeprobe:owner_item');
            custom++;
        }
    }
    assert.equal(ids.size,133);
    assert.equal(custom,1);
    assert.equal(basins.size,4);
    const summary={world,mode,sha256:expected,runs,unique:ids.size,basins:basins.size,custom,passed:true};
    write(result+'-drop-compat.json',summary);
    console.log('PASS',JSON.stringify(summary));
}

const [command,...args]=process.argv.slice(2);
if(command==='build'&&args.length===1)build(...args);
else if(command==='prepare'&&args.length===3)prepare(...args);
else if(command==='run'&&args.length===2)await run(...args);
else throw Error('Expected build <Forge install> | prepare <Forge install> <new folder> <test JAR> | run <folder> <profile>');

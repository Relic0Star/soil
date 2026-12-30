// --check needs only Node and the committed reports. Only the private run and
// --record open a stopped test world, using the integration suite's NBT reader.
import assert from 'node:assert/strict';
import {savedBlock} from '../../test/integration/saved-block.mjs';
import {spawnSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {cases} from '../../test/integration/cases.mjs';
import {inventory,receipt} from './common-profiles.mjs';

const root=fileURLToPath(new URL('../../',import.meta.url));
const read=name=>fs.readFileSync(path.join(root,name),'utf8');
const json=name=>JSON.parse(read(name));
const digest=(data,algorithm='sha256')=>createHash(algorithm).update(data).digest('hex');
const hashObject=value=>digest(JSON.stringify(value));
const versions={minecraft:'1.20.1',forge:'47.4.32',java:17,regionForge:'0.5.9',pluginBridge:'0.1.5'};
const core='regionforge-1.20.1-0.5.9.jar';
const mods=[...json('test/integration/mods.json'),...json('test/integration/create.json')];
const external=json('plugin-bridge/test/plugins.json').filter(p=>p.type!=='forge'&&!p.name.startsWith('EssentialsX-'));
const probes=['test-bukkit.jar','test-spigot.jar','test-paper.jar','test-interop.jar'];
const expansions=external.filter(p=>p.name.startsWith('Expansion-')).map(p=>p.name);
const plugins=external.filter(p=>!expansions.includes(p.name)).map(p=>p.name);
assert.equal(new Set(mods.map(m=>m.filename)).size,8);
assert.equal(mods.length,8);
assert.equal(plugins.length,5);
assert.deepEqual(expansions,['Expansion-Player-2.0.9.jar']);
for(const {filename,sha512,size} of mods){
    assert.match(filename,/^[\w.+-]+\.jar$/);
    assert.match(sha512,/^[a-f0-9]{128}$/);
    assert.ok(Number.isSafeInteger(size)&&size>0);
}

const expectedDisk={
    dataVersion:3465,chunk:[0,0],
    blocks:[[2,80,2,'create:andesite_casing'],[3,80,2,'farmersdelight:stove','north'],[4,80,2,'minecraft:chest','west']],
    chest:{id:'minecraft:chest',slot:5,item:'create:andesite_alloy',count:11}
};
export function inspectMixedChunk(chunk){
    const blocks=expectedDisk.blocks.map(([x,y,z])=>{
        const {Name,Properties}=savedBlock(chunk,x,y,z);
        return x===2?[x,y,z,Name]:[x,y,z,Name,Properties?.facing];
    });
    const chests=chunk.block_entities.filter(b=>b.x===4&&b.y===80&&b.z===2);
    assert.equal(chests.length,1,'expected one block entity at 4 80 2');
    const {id,Items}=chests[0];
    assert.ok(Array.isArray(Items)&&Items.length===1,'expected exactly one chest stack');
    const [{Slot:slot,id:item,Count:count}]=Items;
    const disk={dataVersion:chunk.DataVersion,chunk:[chunk.xPos,chunk.zPos],blocks,chest:{id,slot,item,count}};
    assert.deepEqual(disk,expectedDisk,'mixed save does not match the placed blocks and stack');
    return disk;
}
export async function readMixedSave(dir,world){
    const {openTestSave}=await import('../../test/integration/anvil.mjs');
    const {checkPalette}=await import('../../test/integration/region-audit.mjs');
    const chunk=openTestSave(dir,world).read('','region',0,0);
    const disk=inspectMixedChunk(chunk);
    checkPalette(chunk.sections.find(s=>s.Y===5).block_states,false);
    return disk;
}
export function mixedWorld(label){
    assert.match(label,/^[a-z0-9-]{1,32}$/);
    return 'rf-mixed-'+label;
}
// Preserve just enough of the first stopped world to replay its disk check
// after the second JVM has rewritten the live chunk. Never publish this copy.
export function saveFirstStop(dir,world){
    const copy=path.join(dir,world+'-first-stop');
    fs.mkdirSync(copy);
    fs.mkdirSync(path.join(copy,'region'));
    for(const name of ['level.dat','region/r.0.0.mca'])
        fs.copyFileSync(path.join(dir,world,name),path.join(copy,name),fs.constants.COPYFILE_EXCL);
}

function regular(dir,name){
    const file=path.join(dir,name),stat=fs.lstatSync(file);
    assert.ok(stat.isFile()&&stat.nlink===1&&fs.realpathSync(file)===file,name);
    return fs.readFileSync(file);
}
export function mixedInventory(dir){
    const files={};
    for(const folder of ['mods','plugins','plugins/PlaceholderAPI/expansions','soil-libs']){
        for(const name of fs.readdirSync(path.join(dir,folder)).filter(n=>/\.jar$/i.test(n)).sort()){
            const key=folder+'/'+name,bytes=regular(dir,key);
            files[key]=digest(bytes);
            const mod=folder==='mods'&&mods.find(m=>m.filename===name);
            if(mod){
                assert.equal(bytes.length,mod.size,name);
                assert.equal(digest(bytes,'sha512'),mod.sha512,name);
            }
        }
    }
    // A candidate can run before its common-results.json has been published.
    const actual=Object.fromEntries(Object.entries(files).map(([key,sha])=>[path.basename(key),sha]));
    assert.deepEqual(files,expectedFiles(actual,actual),'mixed deployment');
    return files;
}
function expectedFiles(build,forge){
    const files=inventory('essentials',build);
    for(const key of Object.keys(files))if(key.startsWith('plugins/'))delete files[key];
    for(const {filename} of mods)files['mods/'+filename]=forge[filename];
    files['mods/test-soilcheck.jar']=build['test-soilcheck.jar'];
    for(const name of probes)files['plugins/'+name]=build[name];
    for(const {name,sha256} of external)
        files[(expansions.includes(name)?'plugins/PlaceholderAPI/expansions/':'plugins/')+name]=sha256;
    for(const [key,sha] of Object.entries(files))assert.match(sha,/^[a-f0-9]{64}$/,key);
    return files;
}

export const startChecks=['Done (','Starting Minecraft server on 127.0.0.1:0','Soil plugins 0.1.5 | enabled=9 failed=0',
    'Using dev.soil.worldedit.SoilAdapter as the Bukkit adapter','WITNESS mod-to-plugin plugin:ready primary=true',
    'WITNESS plugin-to-mod mod:ready','WITNESS async-to-owner'];
export const commandChecks=['plugin:soilinterop/reply','mod:soilcheck/check','Hello CONSOLE dedicated online=0',
    '[Vault] Permission: LuckPerms','PlaceholderAPI (2.11.6)','Running LuckPerms v5.5.103','dimensions=unreviewed-mods'];
export const stateCheck='[Server] SOIL_MIXED_STATE_OK',savedCheck='Saved the game';
export const stopChecks=['WITNESS disable','Soil plugin runtime closed','All dimensions are saved'];
const checks=[...startChecks,...commandChecks,stateCheck,savedCheck,...stopChecks];
export function checkMixedLog(log){
    for(const token of checks)assert.ok(log.includes(token),'missing '+token);
    assert.match(log,/\bjava version 17(?:[.\s]|$)/im);
    for(const token of ['minecraft (1.20.1)','forge (47.4.32)','regionforge (0.5.9)',
        ...mods.map(m=>' : '+m.slug.replaceAll('-','')+' (')])
        assert.ok(log.includes(token),'missing Forge listing '+token);
    assert.doesNotMatch(log,/^SEVERE:|^Exception in thread|^Caused by:|\/(?:ERROR|FATAL)\]|^java\..*(?:Error|Exception):|joined the game/m);
    assert.equal(log.split('Done (').length,2,'expected one startup');
    const state=log.indexOf(stateCheck),saved=log.indexOf(savedCheck,state);
    assert.ok(state>log.indexOf('Done (')&&saved>state&&log.indexOf(stopChecks.at(-1),saved)>saved,'save/stop order');
}

// Derive the complete public schema from the pinned suite. Never spread local
// test data into a publishable object, even if it passed the private checks.
export function mixedEvidence(commonText,index,createText){
    const common=JSON.parse(commonText);
    for(const [key,value] of Object.entries(versions))assert.equal(common[key],value,key);
    assert.deepEqual([index.version,index.game,index.forge,index.java],['0.5.9','1.20.1','47.4.32',17]);
    assert.equal(index.cases.length,147);
    assert.deepEqual(index.cases.map(c=>c.id),cases().map(c=>c.id),'incomplete core suite');
    assert.equal(index.modSha256,common.sha256[core],'common and core build mismatch');
    const entries=index.cases.filter(row=>row.id==='create');
    assert.equal(entries.length,1);
    assert.equal(digest(createText),entries[0].sha256,'stale Forge mod evidence');
    const create=JSON.parse(createText);
    assert.equal(create.mode,'create');
    assert.equal(create.sha256[core],index.modSha256);
    assert.deepEqual(Object.keys(create.sha256).sort(),[core,...mods.map(m=>m.filename)].sort());
    const files=expectedFiles(common.sha256,create.sha256);
    const summary={...versions,commonSha256:digest(commonText),coreSha256:index.modSha256,
        modManifestSha256:hashObject(mods.map(({filename,size,sha512})=>({filename,size,sha512}))),
        inventorySha256:receipt(files),forgeMods:mods.map(m=>m.filename),testMod:'test-soilcheck.jar',
        plugins,testPlugins:probes,expansions,enabledPlugins:9,clientLogins:0,dimensions:'unreviewed-mods',
        runs:[false,true].map(restart=>({restart,code:0,consoleChecks:checks.length,anvil:expectedDisk}))};
    return {files,summary};
}
export function checkMixedLocal(local,world,files){
    assert.deepEqual(local,{world,sha256:files,results:[false,true].map(restart=>({restart,checks,code:0,disk:expectedDisk}))},
        'mixed test files, stop sequence or Anvil data do not match');
}
export function checkMixedReport(proof,evidence){
    assert.deepEqual(proof,evidence.summary,'mixed summary has stale, unexpected or missing fields');
}
async function verifyLocal(dir,label,files){
    const world=mixedWorld(label),base='test-results/mixed-'+label;
    assert.equal(regular(dir,'.regionforge-test-only').toString().trim(),'Disposable test server.');
    const local=JSON.parse(regular(dir,base+'.json'));
    checkMixedLocal(local,world,files);
    assert.deepEqual(mixedInventory(dir),files,'mixed JAR files changed after testing');
    for(const [i,run] of local.results.entries()){
        checkMixedLog(regular(dir,base+'-'+i+'.log').toString());
        const disk=await readMixedSave(dir,i===0?world+'-first-stop':world);
        assert.deepEqual(disk,run.disk);
    }
}
async function main(args){
    const [action,dir,label]=args;
    assert.ok((action==='--check'&&args.length===1)||(action==='--record'&&args.length===3&&dir.trim()),
        'node plugin-bridge/test/mixed-proof.mjs --record <test directory> <tag> | --check');
    if(action==='--record')mixedWorld(label);
    // Reuse the full check for all common profiles and the registry regression.
    const checked=spawnSync(process.execPath,['plugin-bridge/test/common-report.mjs','--check'],
        {cwd:root,stdio:'inherit',windowsHide:true});
    if(checked.error)throw checked.error;
    assert.equal(checked.status,0,'common report verification failed');
    const suite='docs/results/v0.5.9/';
    const evidence=mixedEvidence(read('plugin-bridge/common-results.json'),json(suite+'index.json'),read(suite+'create.json'));
    const target='plugin-bridge/mixed-results.json';
    if(action==='--record'){
        await verifyLocal(fs.realpathSync(dir),label,evidence.files);
        fs.writeFileSync(path.join(root,target),JSON.stringify(evidence.summary,null,2)+'\n',{flag:'wx'});
    }
    checkMixedReport(json(target),evidence);
    console.log('PASS mixed Forge and plugin report, two clean stops and matching Anvil data, no client login');
}
if(process.argv[1]&&fs.existsSync(process.argv[1])&&fs.realpathSync(process.argv[1])===fileURLToPath(import.meta.url))
    await main(process.argv.slice(2));

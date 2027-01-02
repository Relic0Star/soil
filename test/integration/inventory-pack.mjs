// Extend a newly prepared machine-create test fixture. Never replace installed mods.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {checkFixture,expectedMods} from './forge-matrix.mjs';
import {cells,verifyPolicy} from './forge-logistics.mjs';
import {preflight} from './test-policy.mjs';

const here=fileURLToPath(import.meta.url),root=path.resolve(path.dirname(here),'../..');
const extra=JSON.parse(fs.readFileSync(new URL('./inventory-mods.json',import.meta.url),'utf8'));
const previous=expectedMods('v2-create');
const own=['regionforge-1.20.1-0.5.9.jar','regionforgeprobe.jar'];
export const inventoryJars=Object.freeze([...previous,...extra].map(m=>m.filename).sort());
// A locked file can also supply nested mods. Pin all IDs independently of the report.
const packIds=['ae2','balm','clumps','create','farmersdelight','ferritecore','flywheel','guideme','jade','kuma_api',
    'mekanism','mixinextras','modernfix','pipez','ponder','refinedstorage','sophisticatedbackpacks',
    'sophisticatedcore','sophisticatedstorage','waystones'];
const protectedIds=[...packIds,'regionforgeprobe'].sort();
// The optional backpack mod supplies 33 items referenced by Storage's advancements.
const projects=['sophisticated-core','sophisticated-storage','pipez','mekanism','guideme','ae2','refined-storage',
    'sophisticated-backpacks'];
assert.deepEqual(extra.map(m=>m.slug),projects);
for(const m of extra){
    assert.match(m.filename,/^[a-zA-Z0-9_+.-]+\.jar$/);
    assert.match(m.id,/^[a-zA-Z0-9]+$/);
    assert.match(m.project,/^[a-zA-Z0-9]+$/);
    assert.equal(m.url,'https://cdn.modrinth.com/data/'+m.project+'/versions/'+m.id+'/'+m.filename);
    assert.match(m.sha512,/^[a-f0-9]{128}$/);
    for(const id of m.required)assert.ok(extra.some(dep=>dep.project===id));
}
function verify(data,m){
    assert.equal(data.length,m.size,m.filename);
    assert.equal(crypto.createHash('sha512').update(data).digest('hex'),m.sha512,m.filename);
}
function check(dir,records,baseline,local=baseline?[]:own){
    preflight(dir);
    const read=name=>{
        const file=path.join(dir,name);
        assert.ok(fs.lstatSync(file).isFile(),name);
        return fs.readFileSync(file);
    };
    assert.equal(read('.regionforge-test-only').toString().trim(),'Disposable test server.');
    if(baseline)assert.ok(!fs.existsSync(path.join(dir,'config/regionforge.properties')));
    else assert.equal(read('config/regionforge.properties').toString().replaceAll('\r',''),
        'workers=4\ntrusted-mods=\ncompatibility-profile=strict\n');
    const mods=path.join(dir,'mods');
    assert.ok(fs.lstatSync(mods).isDirectory());
    assert.deepEqual(fs.readdirSync(mods).sort(),[...local,...records.map(m=>m.filename)].sort());
    for(const name of local)assert.ok(read('mods/'+name).equals(fs.readFileSync(path.join(root,'build',name))),name);
    for(const m of records)verify(read('mods/'+m.filename),m);
}
export function checkInventoryPack(dir,baseline=false){
    check(dir,[...previous,...extra],baseline);
}

// Both planning tests keep their original two-JAR default. The extra mode
// accepts only the complete pinned installation, never an arbitrary mod list.
export function planningFixture([folder,profile,flag,...rest]){
    const industrial=flag==='--industrial';
    assert.ok(folder&&/^[a-z0-9-]+$/.test(profile??'')&&!rest.length&&(flag===undefined||industrial));
    const dir=fs.realpathSync(folder);
    let expected;
    function verifyFiles(receipt){
        if(industrial)checkInventoryPack(dir);
        else preflight(dir);
        // Pin the checked installation once. Bind the report to every file,
        // including third-party JARs whose lock file uses SHA-512.
        expected??=Object.fromEntries([...own,...(industrial?inventoryJars:[])].map(name=>{
            const base=own.includes(name)?path.join(root,'build'):path.join(dir,'mods');
            return [name,crypto.createHash('sha256').update(fs.readFileSync(path.join(base,name))).digest('hex')];
        }));
        if(!industrial)assert.deepEqual(checkFixture(dir,'v2-api',...own),expected);
        if(arguments.length)assert.deepEqual(receipt,expected);
    }
    async function review(batch,active){
        assert.match(active,/\bblockEntityClocks=true\b/);
        assert.match(active,/\bliveGuard=unreviewed-mods\b/);
        if(industrial)return inventoryPolicy(batch);
        assert.match(active,/\bfeature=machines blockedBy=regionforgeprobe\b/);
        return {};
    }
    return {root:dir,profile,mode:industrial?'strict':'guard',verifyFiles,review};
}

// The control contains only the two powered scenario probes. Ordinary Forge baselines
// intentionally continue to reject any extra JAR, including this probe.
export function checkPowerPack(dir,baseline=false){
    if(!baseline)return checkInventoryPack(dir);
    check(dir,[...previous,...extra],true,['rfpowercontrol.jar']);
}

export function verifyInventoryPolicy(policy,blockedMods){
    assert.deepEqual(blockedMods,protectedIds);
    verifyPolicy(policy,protectedIds.length,'strict');
    for(const row of policy)assert.deepEqual(row.blockedBy,protectedIds.slice(0,12),row.feature);
}

async function verifyLoaded(batch,ids){
    const loaded=await batch('forge mods');
    const all=[...loaded.matchAll(/ : ([a-z0-9_]+) \(/g)].map(m=>m[1]).sort();
    assert.deepEqual(all,[...ids,'minecraft','forge'].sort());
}

export async function powerPolicy(batch,baseline=false){
    if(!baseline)return inventoryPolicy(batch);
    await verifyLoaded(batch,[...packIds,'rfpowercontrol']);
    return {policy:null,blockedMods:[]};
}

export async function inventoryPolicy(batch,baseline=false){
    const ids=baseline?packIds:protectedIds;
    await verifyLoaded(batch,baseline?ids:[...ids,'regionforge']);
    if(baseline)return {policy:null,blockedMods:[]};
    const mods=[];
    let policy;
    for(let page=1;page<=Math.ceil(ids.length/8);page++){
        const [header,...rows]=(await batch('regionforge compat report '+page)).split(/\r?\n/)
            .filter(l=>l.includes('{"type":"compat')).map(l=>JSON.parse(l.slice(l.indexOf('{"type":"compat'))));
        assert.deepEqual([header.type,header.mode,header.profile,header.entries,header.page,header.pages,header.liveGuard],
            ['compat','auto','strict',ids.length,page,Math.ceil(ids.length/8),'unreviewed-mods']);
        assert.equal(header.nextPage,page===header.pages?0:page+1);
        if(page===1)policy=rows.filter(r=>r.type==='compat_feature');
        const slice=rows.filter(r=>r.type==='compat_mod');
        assert.equal(slice.length,Math.min(8,ids.length-mods.length));
        mods.push(...slice);
    }
    const blockedMods=mods.map(m=>m.id);
    verifyInventoryPolicy(policy,blockedMods);
    for(const m of mods){
        assert.equal(m.legacyTrusted,false,m.id);
        assert.deepEqual(m.reviewed,[],m.id);
        assert.deepEqual(m.blocked,policy.map(r=>r.feature),m.id);
    }
    return {policy,blockedMods};
}

// Check the loaded state at both ends of every pipe, or the single storage chunk per cell.
export async function reloadInventoryChunks(batch,until,paired,whenUnloaded){
    const chunks=cells.flatMap(({x,z})=>paired?[[x,z],[x+16,z]]:[[x,z]]);
    const force=action=>batch(chunks.map(([x,z])=>'forceload '+action+' '+x+' '+z));
    const observe=op=>until(chunks.map(([x,z],i)=>
        'execute '+op+' loaded '+x+' 80 '+z+' run say RF_CHUNK_'+i+'_OK'),
        out=>chunks.every((_,i)=>out.includes('[Server] RF_CHUNK_'+i+'_OK')),40000);
    await batch('save-all flush');
    await force('remove');
    await observe('unless');
    // A chunk may stop ticking before Forge detaches its block entities.
    if(whenUnloaded)await whenUnloaded();
    await force('add');
    await observe('if');
    return chunks.length;
}
if(process.argv[1]&&path.resolve(process.argv[1])===here){
    const [action,folder,...rest]=process.argv.slice(2);
    assert.ok(folder&&!rest.length&&['prepare','check','prepare-baseline','check-baseline'].includes(action),
        'node test/integration/inventory-pack.mjs prepare|check|prepare-baseline|check-baseline <fixture>');
    const dir=fs.realpathSync(folder);
    const baseline=action.endsWith('-baseline');
    if(action.startsWith('prepare')){
        const installed=baseline?[]:previous;
        check(dir,installed,baseline);
        assert.ok(!fs.existsSync(path.join(dir,'test-results')),'Use a fresh test server');
        const all=[];
        for(const m of baseline?[...previous,...extra]:extra){
            assert.equal(path.basename(m.filename),m.filename);
            assert.equal(new URL(m.url).origin,'https://cdn.modrinth.com');
            const cached=path.join(root,'.work','mod-cache',m.filename);
            let data;
            if(fs.existsSync(cached))data=fs.readFileSync(cached);
            else {
                const response=await fetch(m.url,{redirect:'error',signal:AbortSignal.timeout(60000),
                    headers:{'User-Agent':'RegionForge-Local-Verification/0.5.9 (https://github.com/Relic0Star/soil)'}});
                assert.ok(response.ok,m.filename+' HTTP '+response.status);
                data=Buffer.from(await response.arrayBuffer());
            }
            verify(data,m);
            all.push([m.filename,data]);
        }
        check(dir,installed,baseline);
        for(const [name,data] of all)fs.writeFileSync(path.join(dir,'mods',name),data,{flag:'wx'});
    }
    checkInventoryPack(dir,baseline);
    console.log('Verified 16 SHA-512 locked mod JARs and '+(baseline?'no Soil or test probe.':'the strict local core and probe.'));
}

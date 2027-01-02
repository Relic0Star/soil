// node test/integration/forge-logistics.mjs <marked fixture> <fresh prefix> baseline|strict|scoped
// node test/integration/forge-logistics.mjs compare <baseline.json> <strict-or-scoped.json>
// Baseline has only the locked pack. Never remove JARs or change approval settings here.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {lab,nums} from './lab.mjs';
import {checkFixture,expectedMods} from './forge-matrix.mjs';
import {preflight} from './test-policy.mjs';

export const core='regionforge-1.20.1-0.5.9.jar';
const digest=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
const stack=(Slot,id,Count,tag)=>({Slot,id,Count,...(tag?{tag}:{})});
const rice='farmersdelight:rice', cooked='farmersdelight:cooked_rice';
const nugget=stack(0,'minecraft:gold_nugget',3);
const jam=Array.from({length:27},(_,i)=>stack(i,'minecraft:cobblestone',64));
export function cargo(lane) {
    return [rice,rice,'minecraft:paper'].map((id,i)=>stack(i,id,4-i,
        {route:{lane,serial:'shipment-'+i,steps:[lane,17,-3]},batch:'soil'}));
}
const snbt=s=>'{Slot:'+s.Slot+'b,id:"'+s.id+'",Count:'+s.Count+'b'+
    (s.tag?',tag:'+JSON.stringify(s.tag):'')+'}';
const contents=items=>'{Items:['+items.map(snbt).join(',')+']}';
const pos=p=>p.join(' ');

export const cells=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z])).map(([x,z],id)=>{
    const p=(dx,y,dz=4)=>[x+dx,y,z+dz];
    return {id,x,z,source:p(15,82),feed:p(15,81),basket:p(16,81),drain:p(16,80),
        power:p(16,80,5),sink:p(17,80),stove:p(22,80),pot:p(22,81),top:p(22,82),side:p(21,81),
        controls:Array.from({length:8},(_,i)=>[p(i+3,86,10),p(i+3,85,10),p(i+3,84,10)])};
});

function build(c) {
    const set=(p,b)=>'setblock '+pos(p)+' '+b;
    return [set(c.sink,'barrel'+contents(jam)),set(c.drain,'hopper[facing=east]'),
        set(c.power,'redstone_block'),set(c.basket,'farmersdelight:wooden_basket[facing=up]'),
        set(c.feed,'hopper[facing=east]'),set(c.source,'barrel'+contents(cargo(c.id))),
        set(c.stove,'farmersdelight:stove[lit=true]'),set(c.pot,'farmersdelight:cooking_pot'),
        set(c.top,'hopper[facing=down]'+contents([stack(0,rice,1)])),
        set(c.side,'hopper[facing=east]'+contents([stack(0,'minecraft:bowl',1)]))];
}
function controls(c,index,block) {
    return 'fill '+pos(c.controls[0][index])+' '+pos(c.controls.at(-1)[index])+' '+block;
}

// The source hopper crosses x=15 -> x=16. Hold the second hopper with redstone,
// then remove power while the destination remains full across a server restart.
const has=(p,items)=>items.map(s=>'if data block '+pos(p)+' Items['+snbt(s)+']').join(' ');
const empty=p=>'unless data block '+pos(p)+' Items[0]';
function checks(c,stage) {
    const locked=stage==='locked',drained=stage==='drained';
    const carrier=locked?c.basket:drained?c.sink:c.drain;
    return ['if block '+pos(c.drain)+' hopper[enabled='+!locked+'] '+has(carrier,cargo(c.id)),
        [c.source,c.feed,c.basket,c.drain].filter(p=>p!==carrier).map(empty).join(' '),
        drained?'unless data block '+pos(c.sink)+' Items[3]':has(c.sink,[jam[0],jam[26]]),
        'if data block '+pos(c.pot)+' Inventory.Items[{Slot:8,id:"'+cooked+'",Count:1b}] '+empty(c.top)+' '+empty(c.side),
        c.controls.map(row=>has(row[2],[nugget])).join(' ')];
}
async function reach(until,stage,conditions) {
    const markers=conditions.map((_,i)=>'RF_LOGISTICS_'+stage+'_'+i+'_OK');
    const commands=conditions.map((condition,i)=>'execute '+condition+' run say '+markers[i]);
    await until(commands,s=>markers.every(m=>s.includes('[Server] '+m)),30000);
}

export function verifyPolicy(rows,entries,mode) {
    const keys=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires'];
    assert.deepEqual(rows.map(r=>r.feature),keys);
    for(const row of rows) {
        const reviewed=mode==='scoped'&&['machines','hoppers'].includes(row.feature);
        assert.equal(row.reviewClear,reviewed,row.feature);
        assert.equal(row.blockedCount,reviewed?0:entries,row.feature);
        assert.equal(row.reasons.includes('mod-review'),!reviewed,row.feature);
        assert.equal(row.state,'blocked');
        if(reviewed)assert.ok(row.reasons.includes(row.feature==='machines'?'forge-ticker-owner':'forge-inventory-owner'));
    }
}

function verifyCounters(stats) {
    assert.equal(stats.hopperTransfers,0,'item copies in extended packs must stay on the owner');
    assert.equal(stats.joinedMachineTicks,0,'a cooldown may still invoke a modded ticker');
}

async function review(batch,pack,mode) {
    const loaded=await batch('forge mods');
    const ids=['farmersdelight','waystones','balm','jade','clumps','ferritecore','modernfix'];
    if(pack==='create')ids.push('create');
    for(const id of ids)assert.ok(loaded.includes(' : '+id+' ('),'Missing '+id);
    assert.equal(loaded.includes(' : regionforge ('),mode!=='baseline');
    if(mode==='baseline')return null;
    const out=await batch('regionforge compat report 1');
    const [head,...rows]=out.split(/\r?\n/).filter(l=>l.includes('{"type":"compat'))
        .map(l=>JSON.parse(l.slice(l.indexOf('{"type":"compat'))));
    assert.equal(head?.type,'compat');
    assert.equal(head.mode,'auto');
    assert.equal(head.profile,'strict');
    assert.equal(head.entries,pack==='create'?12:9);
    const features=rows.filter(r=>r.type==='compat_feature');
    verifyPolicy(features,head.entries,mode);
    return features;
}

export function verifySlots(actual,expected) {
    assert.ok(Array.isArray(actual));
    const items=[...actual].sort((a,b)=>a.Slot-b.Slot);
    assert.deepEqual(items,expected);
    return items;
}

// Read only after the JVM has saved and stopped. Check every container and slot,
// including empty intermediate inventories and both tags of the same item ID.
function audit(save,stage) {
    const chunks=new Map(),evidence=[];
    const take=(p,id,expected,custom=false)=>{
        const [x,y,z]=p,key=[x>>4,z>>4].join(',');
        if(!chunks.has(key)) {
            const chunk=save.read('','region',x>>4,z>>4);
            assert.equal(chunk.xPos,x>>4);
            assert.equal(chunk.zPos,z>>4);
            chunks.set(key,chunk.block_entities);
            const dropped=save.read('','entities',x>>4,z>>4)?.Entities??[];
            assert.ok(!dropped.some(e=>e.id==='minecraft:item'&&(e.Item?.tag?.route||e.Pos[1]>=70)),'Unexpected dropped cargo');
        }
        const found=chunks.get(key).filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(found.length,1,'missing or duplicate block entity at '+pos(p));
        const b=found[0];
        assert.equal(b.id,id,pos(p));
        const items=verifySlots(custom?b.Inventory.Items:b.Items,expected);
        evidence.push({p,id,items});
    };
    const barrel='minecraft:barrel', hopper='minecraft:hopper';
    const jammed=stage==='jammed';
    for(const c of cells) {
        take(c.source,barrel,[]);
        take(c.feed,hopper,[]);
        take(c.basket,'farmersdelight:basket',[]);
        take(c.drain,hopper,jammed?cargo(c.id):[]);
        take(c.sink,barrel,jammed?jam:cargo(c.id));
        take(c.top,hopper,[]);
        take(c.side,hopper,[]);
        take(c.stove,'farmersdelight:stove',[],true);
        take(c.pot,'farmersdelight:cooking_pot',[stack(8,cooked,1)],true);
        for(const [from,through,to] of c.controls) {
            take(from,barrel,[]);
            take(through,hopper,[]);
            take(to,barrel,[nugget]);
        }
    }
    assert.equal(chunks.size,8);
    const canonical=JSON.stringify(evidence,(_,v)=>v&&typeof v==='object'&&!Array.isArray(v)
        ?Object.fromEntries(Object.keys(v).sort().map(k=>[k,v[k]])):v);
    return {stage,chunks:chunks.size,containers:evidence.length,inventorySha256:digest(canonical)};
}

async function run(dir,profile,mode) {
    assert.match(profile,/^[a-z0-9-]{1,30}$/);
    assert.ok(['baseline','strict','scoped'].includes(mode));
    const root=fs.realpathSync(dir),file=name=>path.join(root,name);
    preflight(root);
    const pack=fs.existsSync(file('mods/'+expectedMods('v2-create').at(-1).filename))?'create':'mods';
    const hashes=checkFixture(root,'v2-'+pack,core,'regionforgeprobe.jar');
    if(mode==='baseline')assert.ok(!Object.hasOwn(hashes,core),'Remove Soil only from a dedicated baseline fixture');
    else assert.equal(hashes[core],digest(fs.readFileSync(new URL('../../build/'+core,import.meta.url))));
    for(const name of ['server.properties','eula.txt']) {
        const st=fs.lstatSync(file(name));
        assert.ok(st.isFile()&&st.nlink===1);
    }
    const dest=file('test-results');
    if(fs.existsSync(dest)) {
        assert.ok(fs.lstatSync(dest).isDirectory());
        for(const suffix of ['.json','.log','-1.log'])
            assert.ok(!fs.existsSync(path.join(dest,'rf-logistics-'+profile+suffix)),'Use a fresh prefix');
    }
    const {openTestSave}=await import('./anvil.mjs');
    const props=fs.readFileSync(file('server.properties'));
    try {
        const {session,save,results}=lab(root,profile,mode,'logistics');
        assert.deepEqual(results.sha256,hashes);
        results.pack=pack;
        for(const stage of ['jammed','drained']) {
            preflight(root);
            assert.deepEqual(checkFixture(root,'v2-'+pack,core,'regionforgeprobe.jar'),hashes);
            await session(async({batch,until,n})=>{
                const policy=await review(batch,pack,mode);
                if(!n)await batch(cells.map(({x,z})=>'forceload add '+[x,z,x+31,z+15].join(' ')));
                await reach(until,'ready',cells.flatMap(c=>[c.feed,c.basket].map(p=>'if loaded '+pos(p))));
                const waitFor=s=>reach(until,s,cells.flatMap(c=>checks(c,s)));
                if(!n) {
                    await batch(cells.flatMap(build));
                    // Keep enough consecutive hoppers to reveal a mistaken admission
                    // of cooldown-only tickers in the scoped run.
                    await batch([...[0,2].flatMap(i=>cells.map(c=>controls(c,i,'barrel'+(i===0?contents([nugget]):'')))),
                        ...cells.map(c=>controls(c,1,'hopper[facing=down]'))]);
                    await waitFor('locked');
                    await batch(cells.map(c=>'setblock '+pos(c.power)+' air'));
                }
                await waitFor('jammed');
                const time=s=>Number(s.match(/The time is (\d+)/)?.[1]);
                const start=time(await batch('time query gametime'));
                assert.ok(Number.isSafeInteger(start));
                await until('time query gametime',s=>time(s)-start>=20);
                await waitFor('jammed');
                if(n) {
                    await batch(cells.map(c=>'data modify block '+pos(c.sink)+' Items set value []'));
                    await waitFor('drained');
                }
                if(mode==='baseline')return {policy,counters:null};
                const stats=nums(await batch('regionforge status'));
                assert.equal(stats.errors,0);
                verifyCounters(stats);
                const {joinedMachineTicks,hopperTransfers,hopperTicks,hopperBatches,hopperPeak}=stats;
                return {policy,counters:{joinedMachineTicks,hopperTransfers,hopperTicks,hopperBatches,hopperPeak}};
            });
            const proof=audit(openTestSave(root,results.world),stage);
            results.runs.at(-1).audit=proof;
            console.log('Checked',pack,mode,JSON.stringify(proof),JSON.stringify(results.runs.at(-1).counters));
        }
        save();
    } finally {
        fs.writeFileSync(file('server.properties'),props);
    }
}

export function compare(baseline,candidate) {
    assert.equal(baseline.mode,'baseline');
    assert.ok(['strict','scoped'].includes(candidate.mode));
    assert.ok(['mods','create'].includes(baseline.pack));
    assert.equal(candidate.pack,baseline.pack);
    const locked=expectedMods('v2-'+baseline.pack).map(m=>m.filename).sort();
    assert.deepEqual(Object.keys(baseline.sha256).sort(),locked);
    for(const value of Object.values(baseline.sha256))assert.match(value,/^[0-9a-f]{64}$/);
    const {[core]:soil,...mods}=candidate.sha256;
    assert.match(soil,/^[0-9a-f]{64}$/);
    assert.deepEqual(mods,baseline.sha256);
    for(const r of [baseline,candidate]) {
        assert.deepEqual(r.runs.map(v=>v.audit.stage),['jammed','drained']);
        for(const [n,run] of r.runs.entries()) {
            assert.match(run.audit.inventorySha256,/^[0-9a-f]{64}$/);
            assert.equal(run.audit.chunks,8);
            assert.equal(run.audit.containers,132);
            if(r.mode==='baseline') {
                assert.equal(run.policy,null);
                assert.equal(run.counters,null);
            } else {
                verifyPolicy(run.policy,r.pack==='create'?12:9,r.mode);
                verifyCounters(run.counters);
            }
        }
        assert.notEqual(r.runs[0].audit.inventorySha256,r.runs[1].audit.inventorySha256);
    }
    assert.deepEqual(candidate.runs.map(r=>r.audit),baseline.runs.map(r=>r.audit));
}

if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)) {
    const [root,profile,mode,...extra]=process.argv.slice(2);
    assert.ok(root&&profile&&mode&&!extra.length,'Expected <dir> <prefix> baseline|strict|scoped or compare <baseline.json> <candidate.json>');
    if(root==='compare') {
        const read=name=>JSON.parse(fs.readFileSync(name,'utf8'));
        const candidate=read(mode);
        compare(read(profile),candidate);
        console.log('PASS Forge logistics A/B',candidate.pack,candidate.mode);
    } else await run(root,profile,mode);
}

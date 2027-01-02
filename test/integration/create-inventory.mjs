// node test/integration/create-inventory.mjs <marked fixture> <fresh prefix> baseline|strict|scoped
// node test/integration/create-inventory.mjs compare <baseline.json> <strict-or-scoped.json>
// Four single Create vaults. Real hoppers are the only code that touches vault contents.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {fileURLToPath} from 'node:url';
import {lab,nums} from './lab.mjs';
import {checkFixture,expectedMods} from './forge-matrix.mjs';
import {core,cells,cargo,verifySlots,verifyPolicy} from './forge-logistics.mjs';
import {preflight} from './test-policy.mjs';

const hash=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
const pos=p=>p.join(' ');
const vaultId='create:item_vault', brass='create:brass_ingot';
export const lanes=cells.map(({x,z,id})=>{
    const at=(dx,y,dz=6)=>[x+dx,y,z+dz];
    return {id,x,z,from:at(15,83),feed:at(15,82),vault:at(16,82),
        drain:at(16,81),power:at(16,81,7),to:at(15,81)};
});

export function shipment(id) {
    const tagged=cargo(id).map((s,i)=>({...s,id:i===2?'create:andesite_alloy':brass}));
    return [...tagged,{Slot:3,id:brass,Count:2}];
}

// Forge ItemStackHandler writes a TAG_Int Slot. Vanilla containers use TAG_Byte.
const snbt=(s,forge)=>'{Slot:'+s.Slot+(forge?'':'b')+',id:"'+s.id+'",Count:'+s.Count+'b'+
    (s.tag?',tag:'+JSON.stringify(s.tag):'')+'}';
function setup(c) {
    const set=(p,b)=>'setblock '+pos(p)+' '+b;
    const items=shipment(c.id).map(s=>snbt(s,false)).join(',');
    return [set(c.to,'barrel'),set(c.drain,'hopper[facing=west]'),set(c.power,'redstone_block'),
        set(c.vault,vaultId+'[axis=x,large=false]'),set(c.feed,'hopper[facing=east]'),
        set(c.from,'barrel{Items:['+items+']}')];
}

async function check(until,locked) {
    const queries=lanes.flatMap(c=>{
        const target=pos(locked?c.vault:c.to)+(locked?' Inventory.Items':' Items');
        const other=pos(locked?c.to:c.vault)+(locked?' Items':' Inventory.Items');
        const conditions=[
            'if block '+pos(c.vault)+' '+vaultId+'[axis=x,large=false] if block '+pos(c.drain)+' hopper[enabled='+!locked+']',
            ...shipment(c.id).map(s=>'if data block '+target+'['+snbt(s,locked)+']'),
            'unless data block '+target+'[4] unless data block '+other+'[0]',
            [c.feed,c.drain,c.from].map(p=>'unless data block '+pos(p)+' Items[0]').join(' ')
        ];
        return conditions.map((s,i)=>({s,marker:'RF_VAULT_'+c.id+'_'+i+'_OK'}));
    });
    const commands=queries.map(({s,marker})=>'execute '+s+' run say '+marker);
    await until(commands,out=>queries.every(({marker})=>out.includes('[Server] '+marker)),20000);
}

export function auditVault(save,stage) {
    assert.ok(['locked','delivered'].includes(stage));
    const locked=stage==='locked',chunks=new Map(),inventory=[];
    let items=0;
    function inspect(p,id,expected) {
        const [x,y,z]=p,key=[x>>4,z>>4].join(',');
        if(!chunks.has(key)) {
            const chunk=save.read('','region',x>>4,z>>4);
            assert.equal(chunk.xPos,x>>4);
            assert.equal(chunk.zPos,z>>4);
            chunks.set(key,chunk.block_entities);
        }
        const matches=chunks.get(key).filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(matches.length,1,'missing or duplicate container at '+pos(p));
        const b=matches[0];
        assert.equal(b.id,id,pos(p));
        if(id===vaultId) {
            assert.equal(b.Size,1);
            assert.equal(b.Length,1);
            assert.equal(b.Inventory.Size,20);
        }
        const slots=verifySlots(id===vaultId?b.Inventory.Items:b.Items,expected);
        items+=slots.reduce((sum,s)=>sum+s.Count,0);
        inventory.push({p,id,slots});
    }
    for(const c of lanes) {
        inspect(c.from,'minecraft:barrel',[]);
        inspect(c.feed,'minecraft:hopper',[]);
        inspect(c.vault,vaultId,locked?shipment(c.id):[]);
        inspect(c.drain,'minecraft:hopper',[]);
        inspect(c.to,'minecraft:barrel',locked?[]:shipment(c.id));
    }
    for(const chunk of save.entityChunks())for(const e of chunk.Entities)
        if(e.id==='minecraft:item')assert.ok(!e.Item?.tag?.route&&![brass,'create:andesite_alloy'].includes(e.Item?.id),
            'Shipment leaked into an item entity');
    assert.equal(items,44);
    assert.equal(chunks.size,8);
    const canonical=JSON.stringify(inventory,(_,v)=>v&&typeof v==='object'&&!Array.isArray(v)
        ?Object.fromEntries(Object.keys(v).sort().map(k=>[k,v[k]])):v);
    return {stage,chunks:chunks.size,containers:inventory.length,items,inventorySha256:hash(canonical)};
}

async function review(batch,mode) {
    const mods=await batch('forge mods');
    assert.ok(mods.includes(' : create (6.0.8)'));
    assert.equal(mods.includes(' : regionforge ('),mode!=='baseline');
    if(mode==='baseline')return null;
    const [head,...rows]=(await batch('regionforge compat report 1')).split(/\r?\n/)
        .filter(l=>l.includes('{"type":"compat')).map(l=>JSON.parse(l.slice(l.indexOf('{"type":"compat'))));
    assert.equal(head?.type,'compat');
    assert.equal(head.mode,'auto');
    assert.equal(head.profile,'strict');
    assert.equal(head.entries,12);
    const policy=rows.filter(r=>r.type==='compat_feature');
    verifyPolicy(policy,12,mode);
    return policy;
}

function counters(stats,mode) {
    const {errors,hopperTransfers,joinedMachineTicks}=stats;
    assert.equal(errors,0);
    assert.equal(hopperTransfers,0,'vault transfers require an owner');
    assert.equal(joinedMachineTicks,0,'an injected ticker may execute during cooldown');
    return {errors,hopperTransfers,joinedMachineTicks};
}

async function run(folder,prefix,mode) {
    assert.match(prefix,/^[a-z0-9-]{1,30}$/);
    assert.ok(['baseline','strict','scoped'].includes(mode));
    const root=fs.realpathSync(folder),file=p=>path.join(root,p);
    const inspect=()=>checkFixture(root,'v2-create',core,'regionforgeprobe.jar');
    preflight(root);
    const initial=inspect();
    if(mode==='baseline')assert.ok(!Object.hasOwn(initial,core),'Use only the eight locked mods in the baseline');
    else assert.equal(initial[core],hash(fs.readFileSync(new URL('../../build/'+core,import.meta.url))));
    for(const name of ['server.properties','eula.txt']) {
        const stat=fs.lstatSync(file(name));
        assert.ok(stat.isFile()&&stat.nlink===1);
    }
    if(fs.existsSync(file('test-results'))) {
        assert.ok(fs.lstatSync(file('test-results')).isDirectory());
        for(const suffix of ['.log','-1.log','.json'])
            assert.ok(!fs.existsSync(file('test-results/rf-createinventory-'+prefix+suffix)),'Use a fresh prefix');
    }
    const {openTestSave}=await import('./anvil.mjs');
    const original=fs.readFileSync(file('server.properties'));
    try {
        const {session,save,results}=lab(root,prefix,mode,'createinventory');
        assert.deepEqual(results.sha256,initial);
        for(const stage of ['locked','delivered']) {
            preflight(root);
            assert.deepEqual(inspect(),initial);
            await session(async({n,batch,until})=>{
                const policy=await review(batch,mode);
                if(!n)await batch(lanes.map(({x,z})=>'forceload add '+[x,z,x+31,z+15].join(' ')));
                await until(lanes.map(c=>'execute if loaded '+pos(c.feed)+' if loaded '+pos(c.vault)+
                    ' run say RF_VAULT_READY_'+c.id),out=>lanes.every(c=>out.includes('[Server] RF_VAULT_READY_'+c.id)));
                if(!n)await batch(lanes.flatMap(setup));
                await check(until,true);
                const time=s=>Number(s.match(/The time is (\d+)/)?.[1]);
                const start=time(await batch('time query gametime'));
                assert.ok(Number.isSafeInteger(start));
                await until('time query gametime',out=>time(out)-start>=20);
                await check(until,true);
                if(n) {
                    await batch(lanes.map(c=>'setblock '+pos(c.power)+' air'));
                    await check(until,false);
                }
                return {policy,counters:mode==='baseline'?null:counters(nums(await batch('regionforge status')),mode)};
            });
            const proof=auditVault(openTestSave(root,results.world),stage);
            results.runs.at(-1).audit=proof;
            console.log('Checked Create vault',mode,JSON.stringify(proof));
        }
        save();
    } finally {
        fs.writeFileSync(file('server.properties'),original);
    }
}

export function compare(base,candidate) {
    assert.equal(base.mode,'baseline');
    assert.ok(['strict','scoped'].includes(candidate.mode));
    assert.deepEqual(Object.keys(base.sha256).sort(),expectedMods('v2-create').map(r=>r.filename).sort());
    const {[core]:soil,...pack}=candidate.sha256;
    assert.match(soil,/^[0-9a-f]{64}$/);
    assert.deepEqual(pack,base.sha256);
    for(const sha of Object.values(pack))assert.match(sha,/^[0-9a-f]{64}$/);
    for(const r of [base,candidate]) {
        assert.deepEqual(r.runs.map(s=>s.audit.stage),['locked','delivered']);
        for(const row of r.runs) {
            assert.equal(row.audit.items,44);
            assert.equal(row.audit.chunks,8);
            assert.equal(row.audit.containers,20);
            assert.match(row.audit.inventorySha256,/^[0-9a-f]{64}$/);
            if(r.mode==='baseline') {
                assert.equal(row.policy,null);
                assert.equal(row.counters,null);
            } else {
                verifyPolicy(row.policy,12,r.mode);
                counters(row.counters,r.mode);
            }
        }
        assert.notEqual(r.runs[0].audit.inventorySha256,r.runs[1].audit.inventorySha256);
    }
    assert.deepEqual(candidate.runs.map(r=>r.audit),base.runs.map(r=>r.audit));
}

if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)) {
    const [dir,profile,mode,...extra]=process.argv.slice(2);
    assert.ok(dir&&profile&&mode&&!extra.length,'Expected <fixture> <prefix> baseline|strict|scoped or compare <baseline.json> <candidate.json>');
    if(dir==='compare') {
        const read=name=>JSON.parse(fs.readFileSync(name,'utf8'));
        const candidate=read(mode);
        compare(read(profile),candidate);
        console.log('PASS Create vault A/B',candidate.mode);
    } else await run(dir,profile,mode);
}

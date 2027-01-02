// Offline tests for the locked fixture. No game, downloader or server required.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {inventoryJars,inventoryPolicy,planningFixture,powerPolicy,reloadInventoryChunks} from './inventory-pack.mjs';
import {comparePower} from './power-compare.mjs';
import {cargo,cells} from './forge-logistics.mjs';
import {compare} from './pipe-transfer.mjs';

const keys=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires'];

test('inventory plans require an explicit industrial flag and a safe label',()=>{
    for(const args of [[],['.','../old'],['.','name','guard'],['.','name','--industrial','more'],
        ['.','name','--industrial=false'],['.','name','--industrial','--industrial']])
        assert.throws(()=>planningFixture(args),assert.AssertionError);
    assert.equal(planningFixture(['.','plan9']).mode,'guard');
    assert.equal(planningFixture(['.','plan9','--industrial']).mode,'strict');
});
const pack=['ae2','balm','clumps','create','farmersdelight','ferritecore','flywheel','guideme','jade','kuma_api',
    'mekanism','mixinextras','modernfix','pipez','ponder','refinedstorage','sophisticatedbackpacks',
    'sophisticatedcore','sophisticatedstorage','waystones'];

function sample(baseline=false) {
    const ids=baseline?pack.slice():[...pack,'regionforgeprobe'].sort();
    const loaded=[...ids,'minecraft','forge',...(baseline?[]:['regionforge'])];
    const policy=keys.map(feature=>({type:'compat_feature',feature,state:'blocked',reviewClear:false,
        reasons:['mod-review'],blockedCount:ids.length,blockedBy:ids.slice(0,12)}));
    const mods=ids.map(id=>({type:'compat_mod',id,legacyTrusted:false,reviewed:[],blocked:keys.slice()}));
    return {loaded,policy,mods,last:0};
}

test('powered controls require the isolated command probe and match all 16 third-party files',async()=>{
    const query=ids=>async command=>{
        assert.equal(command,'forge mods');
        return ids.map(id=>'mod : '+id+' (test)').join('\n');
    };
    const ids=sample(true).loaded;
    const control=await powerPolicy(query([...ids,'rfpowercontrol']),true);
    assert.deepEqual(control,{policy:null,blockedMods:[]});
    for(const extra of [[],['regionforgeprobe'],['rfpowercontrol','regionforge'],['rfpowercontrol','unexpected']])
        await assert.rejects(powerPolicy(query([...ids,...extra]),true));
    await assert.rejects(inventoryPolicy(query([...ids,'rfpowercontrol']),true));

    const files=Object.fromEntries(inventoryJars.map(jar=>[jar,'a'.repeat(64)]));
    const strictFiles={...files,'regionforge-1.20.1-0.5.9.jar':'b'.repeat(64),'regionforgeprobe.jar':'c'.repeat(64)};
    const controlFiles={...files,'rfpowercontrol.jar':'d'.repeat(64)};
    const run={policy:sample().policy,blockedMods:sample().mods.map(m=>m.id),errors:0,hopperTransfers:0,joinedMachineTicks:0};
    const report=(mode,sha256,row)=>({mode,mods:Object.keys(sha256).sort(),sha256,
        commands:{MachinePowerProbe:'e'.repeat(64),StorageNetworkProbe:'f'.repeat(64)},
        runs:[false,true].map(reopened=>({...structuredClone(row),reopened}))});
    const base=report('baseline',controlFiles,control), strict=report('strict',strictFiles,run);
    strict.policy=['workers=4','trusted-mods=','compatibility-profile=strict'];
    comparePower(base,strict);
    for(const change of [
        (b,s)=>delete b.sha256['rfpowercontrol.jar'], (b,s)=>b.sha256[inventoryJars[0]]='0'.repeat(64),
        (b,s)=>b.mods.push('regionforgeprobe.jar'), (b,s)=>s.runs[0].policy[2].blockedCount--,
        (b,s)=>s.runs[1].errors++, (b,s)=>s.runs[1].reopened=false, (b,s)=>b.runs.pop(),
        (b,s)=>s.policy[1]='trusted-mods=unexpected', (b,s)=>b.policy=s.policy,
        (b,s)=>b.commands.StorageNetworkProbe='5'.repeat(64), (b,s)=>delete s.commands.MachinePowerProbe,
        (b,s)=>b.commands.MachinePowerProbe=s.commands.MachinePowerProbe='invalid',
        (b,s)=>{delete b.commands;delete s.commands}
    ]){
        const [b,s]=structuredClone([base,strict]);
        change(b,s);
        assert.throws(()=>comparePower(b,s));
    }
});

function readReport(s,baseline=false) {
    let page=0;
    return inventoryPolicy(async command=>{
        if(command==='forge mods')return s.loaded.map(id=>'mod : '+id+' (test)').join('\n');
        assert.ok(!baseline);
        assert.equal(command,'regionforge compat report '+(++page));
        const head={type:'compat',mode:'auto',profile:'strict',entries:21,page,pages:3,
            nextPage:page===3?s.last:page+1,liveGuard:'unreviewed-mods'};
        return [head,...(page===1?s.policy:[]),...s.mods.slice((page-1)*8,page*8)].map(r=>JSON.stringify(r)).join('\r\n');
    },baseline);
}

test('account for every loaded mod on all three pages and the Forge-only control',async()=>{
    const s=sample();
    assert.deepEqual(await readReport(s),{policy:s.policy,blockedMods:s.mods.map(m=>m.id)});
    assert.deepEqual(await readReport(sample(true),true),{policy:null,blockedMods:[]});
    for(const change of [
        r=>r.loaded.pop(),r=>r.loaded.push('extra'),r=>r.mods.pop(),r=>r.last=1,
        r=>r.mods[12].id=r.mods[1].id,r=>r.mods[20].legacyTrusted=true,
        r=>r.mods[17].reviewed.push('machines'),r=>r.mods[19].blocked.pop(),
        r=>r.policy[0].blockedCount--,r=>r.policy[1].reviewClear=true,r=>r.policy[2].blockedBy.shift()
    ]) {
        const copy=sample();
        change(copy);
        await assert.rejects(readReport(copy));
    }
    // A matching duplicate or substituted ID in both sources must still fail.
    for(const name of ['clumps','unexpected']) {
        const copy=sample();
        copy.loaded[copy.loaded.indexOf('waystones')]=name;
        copy.mods.at(-1).id=name;
        copy.mods.sort((a,b)=>a.id.localeCompare(b.id));
        for(const row of copy.policy)row.blockedBy=copy.mods.slice(0,12).map(m=>m.id);
        await assert.rejects(readReport(copy));
        const control=sample(true);
        control.loaded[control.loaded.indexOf('waystones')]=name;
        await assert.rejects(readReport(control,true));
    }
});

test('require unloading and reloading every storage and pipe chunk',async()=>{
    for(const paired of [false,true]){
        const calls=[],observed=[],count=paired?8:4;
        const actual=await reloadInventoryChunks(async commands=>calls.push(commands),async (commands,ready)=>{
            assert.equal(commands.length,count);
            assert.equal(ready(commands.join('\n')),false);
            const replies=commands.map(c=>'[Server] '+c.split('say ')[1]);
            for(const i of replies.keys())assert.equal(ready(replies.filter((_,j)=>j!==i).join('\n')),false);
            assert.ok(ready(replies.join('\n')));
            observed.push(commands);
        },paired);
        assert.equal(actual,count);
        assert.equal(calls.length,3);
        assert.equal(calls[0],'save-all flush');
        assert.equal(new Set(calls[1]).size,count);
        assert.deepEqual(calls[1].map(c=>c.replace('remove','add')),calls[2]);
        assert.deepEqual(observed[0].map(c=>c.replace('unless loaded','if loaded')),observed[1]);
    }
});

test('an old block entity must detach before tickets are restored',async()=>{
    const calls=[];
    const batch=async commands=>calls.push(typeof commands==='string'?commands:commands[0].split(' ')[1]);
    const until=async commands=>calls.push(commands[0].split(' ')[1]);
    await reloadInventoryChunks(batch,until,false,async()=>{
        await Promise.resolve();
        calls.push('detached');
    });
    assert.deepEqual(calls,['save-all flush','remove','unless','detached','add','if']);
    calls.length=0;
    await assert.rejects(reloadInventoryChunks(batch,until,false,async()=>{throw Error('still attached')}),
        /still attached/);
    assert.deepEqual(calls,['save-all flush','remove','unless']);
});

test('Pipez comparison requires matching tagged cargo and both complete save proofs',()=>{
    const sha256=Object.fromEntries(inventoryJars.map(name=>[name,'a'.repeat(64)]));
    const base={mode:'baseline',sha256,runs:[0,1].map(n=>{
        const inventories=cells.map(({id})=>{
            const items=[];
            for(let batch=0;batch<=n;batch++)for(const item of cargo(id))
                items.push({...item,Slot:items.length,tag:{...item.tag,batch:'pipe-'+batch},realCount:item.Count});
            return {id,items};
        });
        return {reopened:!!n,blockedTicks:n?0:40,reloadedChunks:n?0:8,policy:null,blockedMods:[],
            audit:{inventories,count:36*(n+1),chunks:8}};
    })};
    const strict=structuredClone(base),s=sample();
    strict.mode='strict';
    strict.sha256['regionforge-1.20.1-0.5.9.jar']='b'.repeat(64);
    strict.sha256['regionforgeprobe.jar']='c'.repeat(64);
    for(const run of strict.runs)Object.assign(run,{policy:s.policy,blockedMods:s.mods.map(m=>m.id),
        errors:0,hopperTransfers:0,joinedMachineTicks:0});
    compare(base,strict);
    for(const change of [
        r=>r.runs.pop(),r=>r.runs.reverse(),r=>r.runs[0].blockedTicks=39,
        r=>r.runs[1].policy[4].blockedCount--,r=>r.runs[0].blockedMods.pop(),
        r=>r.runs[1].hopperTransfers++,r=>r.runs[0].reloadedChunks--,
        r=>r.runs[1].audit.count--,r=>r.runs[0].audit.inventories[0].items.pop(),
        r=>r.runs[1].audit.inventories[3].items[5].tag.route.serial='shipment-1',
        r=>r.runs[0].audit.inventories[0].items[0].realCount++,
        r=>r.runs[1].audit.inventories[2].items[4].Slot=0,
        r=>delete r.sha256['regionforgeprobe.jar'],r=>r.sha256[inventoryJars[0]]='d'.repeat(64)
    ]) {
        const copy=structuredClone(strict);
        change(copy);
        assert.throws(()=>compare(base,copy));
    }
    // Even a matching substitution in both reports cannot replace a locked file.
    for(const r of [base,strict]){
        delete r.sha256[inventoryJars[0]];
        r.sha256['unexpected.jar']='e'.repeat(64);
    }
    assert.throws(()=>compare(base,strict));
});

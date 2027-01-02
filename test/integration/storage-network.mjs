// node test/integration/storage-network.mjs <power fixture> <fresh profile> [strict|baseline]
// node test/integration/storage-network.mjs compare <baseline.json> <strict.json>
// Four normal Refined Storage controllers. Commands put cargo only in the source barrels.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {openTestSave} from './anvil.mjs';
import {cargo,cells} from './forge-logistics.mjs';
import {checkPowerPack,powerPolicy,reloadInventoryChunks} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';
import {comparePower,powerCommands} from './power-compare.mjs';
import {savedBlock} from './saved-block.mjs';

const lanes=cells.map(({id,x,z})=>{
    const at=(dx,y=81)=>[x+dx,y,z+4];
    return {id,from:at(13),importer:at(14),cable:at(15),controller:at(15,82),storage:at(16),to:at(17)};
});
const barrel='minecraft:barrel',rs='refinedstorage:',pos=p=>p.join(' ');
const link=rs+'cable[west=true,east=true,up=true]';
// Pinned defaults: importer 1 FE/t, external storage 6 FE/t. Each
// completed delivery is followed by at least 25 ticks with a live link.
const connectedTicks=25,minEnergy=connectedTicks*(1+6);
const placed=lanes.map(({id,cable:[x,y,z]})=>'RF_NETWORK_PLACED lane='+id+' x='+x+' y='+y+' z='+z+' block='+rs+'cable');
const shipment=(id,n)=>cargo(id).map(s=>({...s,tag:{...s.tag,batch:'network-'+n}}));
const delivered=(id,n)=>Array.from({length:n+1},(_,i)=>shipment(id,i)).flat();
const snbt=({Slot,id,Count,tag},source)=>'{'+(source?'Slot:'+Slot+'b,':'')+
    'id:"'+id+'",Count:'+Count+'b,tag:'+JSON.stringify(tag)+'}';

function build({from,importer,cable,controller,storage,to}){
    const set=(p,b)=>'setblock '+pos(p)+' '+b;
    return [set(from,barrel),set(to,barrel),set(importer,rs+'importer[direction=west]'),
        set(storage,rs+'external_storage[direction=east]'),set(cable,rs+'cable'),set(controller,rs+'controller')];
}
function contents(p,items,source){
    const at=pos(p);
    return ['if block '+at+' '+barrel,'unless data block '+at+' Items['+items.length+']',
        ...items.map(s=>'if data block '+at+' Items['+snbt(s,source)+']')].join(' ');
}
function balances(out,received=0){
    const rows=out.split(/\r?\n/).filter(s=>s.includes('RF_NETWORK_ENERGY lane=')).map(nums);
    assert.deepEqual(rows.map(r=>r.lane),lanes.map(l=>l.id));
    for(const {before,stored} of rows){
        assert.ok(Number.isSafeInteger(before)&&before>=0&&stored===before+received);
        if(received)assert.equal(before,0);
    }
    return rows.map(r=>r.stored);
}
async function exercise({batch,until,n},baseline){
    const review=await powerPolicy(batch,baseline);
    const reach=async conditions=>{
        const labels=conditions.map((_,i)=>'RF_NETWORK_'+i+'_OK');
        await until(conditions.map((s,i)=>'execute '+s+' run say '+labels[i]),
            out=>labels.every(l=>out.includes('[Server] '+l)),30000);
    };
    const waitTicks=async ticks=>{
        const time='time query gametime',tick=s=>Number(s.match(/The time is (\d+)/)?.[1]);
        const start=tick(await batch(time));
        assert.ok(Number.isSafeInteger(start));
        let elapsed;
        await until(time,out=>(elapsed=tick(out)-start)>=ticks);
        return elapsed;
    };
    const fill=(round,first=0,end=3)=>batch(lanes.map(({id,from})=>'data modify block '+pos(from)+' Items set value ['+
        shipment(id,round).slice(first,end).map(s=>snbt(s,true)).join(',')+']'));
    const split=pending=>reach(lanes.flatMap(({id,from,to})=>[
        contents(from,pending?shipment(id,2).slice(1):[],true),
        contents(to,[...delivered(id,1),shipment(id,2)[0]],false)]));
    const check=(round,pending=false)=>reach(lanes.flatMap(({id,from,to})=>[
        contents(from,pending?shipment(id,round+1):[],true),contents(to,delivered(id,round),false)]));
    const power=async (action='read',received=0)=>balances(await batch('rfnetwork '+action),received);
    const topology=connected=>reach(lanes.map(l=>[
        'if loaded '+pos(l.from),'if loaded '+pos(l.to),
        'if block '+pos(l.controller)+' '+rs+'controller[energy_type=on]',
        'if block '+pos(l.importer)+' '+rs+'importer[direction=west]',
        'if block '+pos(l.storage)+' '+rs+'external_storage[direction=east]',
        'if block '+pos(l.cable)+' '+(connected?link:'minecraft:air')].join(' ')));
    const energy={},links=[],placements=[];
    let blockedTicks=0,linkBlockedTicks=0,reloadedChunks=0;
    if(!n)await batch(cells.map(({x,z})=>'forceload add '+[x,z,x+31,z+15].join(' ')));
    await reach(lanes.flatMap(l=>[l.from,l.to].map(p=>'if loaded '+pos(p))));
    if(!n){
        await batch(lanes.flatMap(build));
        await waitTicks(30);
        await fill(0);
        await check(-1,true);
        energy.pulse=await power('pulse',1400);
        await check(0);
        energy.firstDelivery=await power();
        assert.ok(energy.firstDelivery.every(v=>v>0&&v<1400));
        // Let the controller actually exhaust its first charge. A second batch must stay
        // untouched across multiple importer cycles until FE returns, with no block changes.
        await until('rfnetwork read',out=>(energy.depleted=balances(out)).every(v=>v===0),30000);
        await fill(1);
        await check(0,true);
        blockedTicks=await waitTicks(45);
        await check(0,true);
        assert.deepEqual(await power(),energy.depleted);
        energy.start=await power('charge',24000);
    }else{
        // Leave both endpoints and the charged controller intact. Replace only the link.
        await check(1);
        await topology(true);
        energy.start=await power();
        assert.ok(energy.start.every(v=>v>0&&v<24000));
        // Prove the original graph can transfer after restart before a
        // neighbour update has any opportunity to repair its connections.
        await fill(2,0,1);
        await split(false);
        await waitTicks(connectedTicks);
        energy.connected=await power();
        assert.ok(energy.connected.every((v,i)=>v>0&&v<energy.start[i]));
        links.push('connected','resumed');
        await batch(lanes.map(l=>'setblock '+pos(l.cable)+' minecraft:air replace'));
        await topology(false);
        energy.cut=await power();
        links.push('cut');
        await fill(2,1);
        await split(true);
        linkBlockedTicks=await waitTicks(45);
        await topology(false);
        await split(true);
        energy.held=await power();
        assert.ok(energy.held.every((v,i)=>v>0&&v<=energy.cut[i]));
        links.push('held');
        // A plain setblock restores geometry but skips Forge's player placement event.
        const out=await batch('rfnetwork reconnect');
        for(const line of out.split(/\r?\n/)){
            const start=line.indexOf('RF_NETWORK_PLACED ');
            if(start>=0)placements.push(line.slice(start));
        }
        assert.deepEqual(placements,placed);
    }
    await topology(true);
    await check(n+1);
    await waitTicks(connectedTicks);
    await check(n+1);
    energy.end=await power();
    assert.ok(energy.end.every((v,i)=>v>0&&v<energy.start[i]));
    if(!n){
        reloadedChunks=await reloadInventoryChunks(batch,until,true);
        await topology(true);
        await check(1);
    }else{
        await topology(true);
        assert.ok(energy.end.every((v,i)=>v<energy.held[i]));
        links.push('reconnected');
    }
    const record={reopened:!!n,reloadedChunks,blockedTicks,linkBlockedTicks,links,placements,energy,...review};
    if(baseline)return record;
    const {errors,hopperTransfers,joinedMachineTicks}=nums(await batch('regionforge status'));
    assert.deepEqual([errors,hopperTransfers,joinedMachineTicks],[0,0,0]);
    return {...record,errors,hopperTransfers,joinedMachineTicks};
}

// Check every saved stack, then compare in shipment order without assuming the same slot allocation.
function verifyCargo({chunks,count,cables,inventories},round){
    assert.deepEqual([chunks,count],[8,36*(round+1)]);
    assert.deepEqual(cables,lanes.map(l=>({pos:l.cable,id:rs+'cable',west:'true',east:'true',up:'true'})));
    assert.deepEqual(inventories.map(l=>l.id),lanes.map(l=>l.id));
    assert.equal(inventories.flatMap(l=>l.items).reduce((sum,s)=>sum+s.Count,0),count);
    return inventories.map(({id,items})=>{
        const wanted=delivered(id,round);
        assert.equal(items.length,wanted.length);
        assert.equal(new Set(items.map(s=>s.Slot)).size,items.length);
        for(const item of items)assert.ok(Number.isInteger(item.Slot)&&item.Slot>=0&&item.Slot<27);
        return wanted.map(s=>{
            const matches=items.filter(i=>i.tag?.batch===s.tag.batch&&i.tag.route?.serial===s.tag.route.serial);
            assert.equal(matches.length,1,id+' '+s.tag.batch+' '+s.tag.route.serial);
            const {Slot,...actual}=matches[0];
            assert.deepEqual(matches[0],{...s,Slot});
            return actual;
        });
    });
}

// Inspect the stopped save independently of the console checks.
function audit(save,round){
    const chunks=new Map(),cables=[];
    function at(p,id,properties={}){
        const [x,y,z]=p,key=[x>>4,z>>4].join(',');
        if(!chunks.has(key))chunks.set(key,save.read('','region',x>>4,z>>4));
        const chunk=chunks.get(key),state=savedBlock(chunk,x,y,z);
        assert.equal(state.Name,id,pos(p));
        for(const [k,v] of Object.entries(properties))assert.equal(state.Properties[k],v,pos(p)+' '+k);
        if(id===rs+'cable'){
            const {west,east,up}=state.Properties;
            cables.push({pos:p,id:state.Name,west,east,up});
        }
        const found=chunk.block_entities.filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(found.length,1,pos(p));
        assert.equal(found[0].id,id,pos(p));
        return found[0];
    }
    const inventories=lanes.map(({id,from,importer,cable,controller,storage,to})=>{
        assert.deepEqual(at(from,barrel).Items,[]);
        at(importer,rs+'importer',{direction:'west'});
        at(cable,rs+'cable',{west:'true',east:'true',up:'true'});
        at(controller,rs+'controller',{energy_type:'on'});
        at(storage,rs+'external_storage',{direction:'east'});
        const items=at(to,barrel).Items;
        return {id,items:items.slice().sort((a,b)=>a.Slot-b.Slot)};
    });
    for(const chunk of save.entityChunks())for(const e of chunk.Entities)
        if(e.id==='minecraft:item')assert.ok(!e.Item?.tag?.route&&!['farmersdelight:rice','minecraft:paper',rs+'cable'].includes(e.Item?.id));
    const count=inventories.flatMap(l=>l.items).reduce((sum,s)=>sum+s.Count,0);
    const evidence={count,chunks:chunks.size,cables,inventories};
    verifyCargo(evidence,round);
    return evidence;
}

function verifyRuns({world,profile,runs}){
    assert.equal(world,'rf-network-'+profile);
    assert.deepEqual(runs.map(r=>r.reopened),[false,true]);
    assert.deepEqual(runs.map(r=>r.reloadedChunks),[8,0]);
    const [first,second]=runs;
    assert.ok(Number.isSafeInteger(first.blockedTicks)&&first.blockedTicks>=45);
    assert.equal(second.blockedTicks,0);
    assert.equal(first.linkBlockedTicks,0);
    assert.ok(Number.isSafeInteger(second.linkBlockedTicks)&&second.linkBlockedTicks>=45);
    assert.deepEqual(first.links,[]);
    assert.deepEqual(second.links,['connected','resumed','cut','held','reconnected']);
    assert.deepEqual([first.placements,second.placements],[[],placed]);
    for(const [n,{energy}] of runs.entries()){
        assert.deepEqual(Object.keys(energy).sort(),n?['connected','cut','end','held','start']:
            ['depleted','end','firstDelivery','pulse','start']);
        for(const values of Object.values(energy))
            assert.ok(Array.isArray(values)&&values.length===lanes.length&&values.every(Number.isSafeInteger));
        assert.ok(energy.end.every((v,i)=>v>0&&v<energy.start[i]));
    }
    assert.deepEqual(first.energy.pulse,lanes.map(()=>1400));
    assert.ok(first.energy.firstDelivery.every(v=>v>0&&v<1400));
    assert.deepEqual(first.energy.depleted,lanes.map(()=>0));
    assert.deepEqual(first.energy.start,lanes.map(()=>24000));
    assert.ok(first.energy.start.every((v,i)=>v-first.energy.end[i]>=minEnergy));
    assert.ok(second.energy.start.every((v,i)=>v<=first.energy.end[i]),'Energy increased over restart');
    const {start,connected,cut,held,end}=second.energy;
    assert.ok(start.every((v,i)=>v-connected[i]>=minEnergy&&connected[i]>=cut[i]
        &&cut[i]>=held[i]&&held[i]-end[i]>=minEnergy));
}

export function compare(base,strict){
    comparePower(base,strict);
    const cargoByBoot=report=>{
        verifyRuns(report);
        return report.runs.map((r,n)=>verifyCargo(r.audit,n+1));
    };
    assert.deepEqual(cargoByBoot(strict),cargoByBoot(base));
}

async function main([folder,profile,mode,...rest]){
    assert.equal(rest.length,0);
    if(folder==='compare'){
        assert.ok(profile&&mode,'Expected baseline and strict JSON reports');
        compare(...[profile,mode].map(f=>JSON.parse(fs.readFileSync(f,'utf8'))));
        console.log('PASS Refined Storage baseline and strict deliveries match on both boots');
        return;
    }
    mode??='strict';
    assert.ok(['strict','baseline'].includes(mode));
    assert.ok(folder&&/^[a-z0-9-]{1,30}$/.test(profile??''));
    const baseline=mode==='baseline';
    const root=fs.realpathSync(folder),props=path.join(root,'server.properties'),logs=path.join(root,'test-results');
    function regular(){
        const st=fs.lstatSync(props);
        assert.ok(st.isFile()&&st.nlink===1);
    }
    checkPowerPack(root,baseline);
    const commands=powerCommands(root,baseline);
    regular();
    if(fs.existsSync(logs))assert.ok(fs.lstatSync(logs).isDirectory());
    for(const suffix of ['.json','.log','-1.log'])
        assert.ok(!fs.existsSync(path.join(logs,'rf-network-'+profile+suffix)),'Use a fresh profile');
    const original=fs.readFileSync(props);
    try{
        const {session,save,results}=lab(root,profile,mode,'network');
        results.commands=commands;
        for(let n=0;n<2;n++){
            await session(context=>exercise(context,baseline));
            checkPowerPack(root,baseline);
            results.runs[n].audit=audit(openTestSave(root,results.world),n+1);
        }
        verifyRuns(results);
        save();
    }finally{
        regular();
        fs.writeFileSync(props,original);
    }
}
if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url))await main(process.argv.slice(2));

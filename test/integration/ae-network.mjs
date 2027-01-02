// node test/integration/ae-network.mjs <inventory fixture> <fresh profile> [strict|baseline]
// node test/integration/ae-network.mjs compare <baseline.json> <strict.json>
// Only the input hopper receives items. The export interface gets a stock request, never cargo.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {cells,core} from './forge-logistics.mjs';
import {checkInventoryPack,inventoryJars,inventoryPolicy,reloadInventoryChunks,verifyInventoryPolicy} from './inventory-pack.mjs';
import {lab,nums} from './lab.mjs';
import {savedBlock} from './saved-block.mjs';

const lanes=cells.map(({id,x,z})=>{
    const at=(dx,y=81)=>[x+dx,y,z+4];
    return {id,feed:at(15,82),input:at(15),drive:at(16),power:at(16,82),output:at(17),
        drain:at(17,80),lock:at(18,80),sink:at(17,79)};
});
const port='ae2:interface',driveId='ae2:drive',cell='ae2:item_storage_cell_1k',powerId='ae2:creative_energy_cell';
const paper='minecraft:paper',barrel='minecraft:barrel',hopper='minecraft:hopper',air='minecraft:air';
const tag=lane=>({route:{lane,serial:'ae-'+lane,steps:[lane,17,-3]},batch:'soil'});
const stack=(lane,Count)=>({Slot:0,id:paper,Count,tag:tag(lane)});
const key=lane=>({'#c':'ae2:i',id:paper,tag:tag(lane)});
const pos=p=>p.join(' ');
const set=(p,b)=>'setblock '+pos(p)+' '+b;
const stages=[['empty','stocked','disconnected','blocked','held','reloaded'],['reopened','held','delivered','stable']];

// A powered grid stocks two per output. After power is removed, only that local
// stock can leave. The tagged balance must still be on the same four 1k cells.
function verifyAudit(audit,n){
    assert.deepEqual([audit.stage,audit.chunks,audit.drops], [n?'delivered':'blocked',8,0]);
    assert.deepEqual([audit.stored,audit.delivered],n?[0,30]:[22,8]);
    assert.deepEqual(audit.inventories,lanes.map(({id})=>({
        id,cell,keys:n?[]:[key(id)],amounts:n?[]:[4+id],items:[stack(id,n?6+id:2)]
    })));
}

export function compare(base,strict){
    assert.deepEqual([base.mode,strict.mode],['baseline','strict']);
    assert.equal(base.policy,undefined);
    assert.deepEqual(strict.policy,['workers=4','trusted-mods=','compatibility-profile=strict']);
    const {[core]:soil,'regionforgeprobe.jar':probe,...pack}=strict.sha256;
    assert.deepEqual(Object.keys(pack).sort(),inventoryJars);
    for(const hash of [soil,probe,...Object.values(pack)])assert.match(hash,/^[0-9a-f]{64}$/);
    assert.deepEqual(base.sha256,pack);
    for(const report of [base,strict]){
        assert.deepEqual(report.mods,Object.keys(report.sha256).sort());
        assert.equal(report.world,'rf-aenetwork-'+report.profile);
        assert.deepEqual(report.runs.map(r=>r.reopened),[false,true]);
        assert.deepEqual(report.runs.map(r=>r.reloadedChunks),[8,0]);
        for(const [n,run] of report.runs.entries()){
            assert.deepEqual(run.observed,stages[n]);
            assert.ok(Number.isSafeInteger(run.blockedTicks)&&run.blockedTicks>=40);
            if(report===base)assert.deepEqual([run.policy,run.blockedMods],[null,[]]);
            else {
                verifyInventoryPolicy(run.policy,run.blockedMods);
                assert.deepEqual([run.errors,run.hopperTransfers,run.joinedMachineTicks],[0,0,0]);
            }
            verifyAudit(run.audit,n);
        }
    }
    assert.deepEqual(strict.runs.map(r=>r.audit),base.runs.map(r=>r.audit));
}

// AE2 15.4.12 uses a generic key with a long "#" for interface stock,
// and parallel keys/amts arrays plus a long total "ic" on the storage cell.
const request=id=>'{"#":2L,'+JSON.stringify(key(id)).slice(1);
const item=(id,count)=>'{Slot:0b,id:"'+paper+'",Count:'+count+'b,tag:'+JSON.stringify(tag(id))+'}';
function build({id,feed,input,drive,power,output,drain,lock,sink}){
    return [set(sink,barrel),set(lock,'minecraft:redstone_block'),set(drain,hopper+'[facing=down]'),
        set(input,port),set(drive,driveId+'{inv:{item0:{id:"'+cell+'",Count:1b}}}'),
        set(output,port+'{config:['+request(id)+']}'),set(power,powerId),set(feed,hopper+'[facing=down]')];
}

function checks({id,feed,input,drive,power,output,drain,lock,sink},stage){
    const empty=stage==='empty',stocked=stage==='stocked'||stage==='disconnected';
    const locked=empty||stocked,done=stage==='delivered'||stage==='stable';
    const powered=empty||stage==='stocked'||done;
    const block=(p,b)=>'if block '+pos(p)+' '+b;
    const absent=(p,k)=>'unless data block '+pos(p)+' '+k;
    const amount=4+id;
    const disk='inv.item0.tag.';
    return [
        [block(power,powered?powerId:air),block(lock,locked?'minecraft:redstone_block':air),
            block(feed,hopper+'[facing=down,enabled=true]'),absent(feed,'Items[0]'),block(input,port),
            absent(input,'config'),absent(input,'storage')].join(' '),
        [block(drive,driveId+'{inv:{item0:{id:"'+cell+'",Count:1b}}}'),
            ...(empty||done?['keys','amts','ic'].map(k=>absent(drive,disk+k)):[
                'if data block '+pos(drive)+' inv.item0.tag{ic:'+amount+'L,amts:[L;'+amount+'L],keys:['+JSON.stringify(key(id))+']}',
                absent(drive,disk+'keys[1]')])].join(' '),
        [block(output,port+'{config:['+request(id)+']'+(stocked?',storage:['+request(id)+']':'')+'}'),
            absent(output,'config[1]'),absent(output,stocked?'storage[1]':'storage'),
            block(drain,hopper+'[facing=down,enabled='+!locked+']'),absent(drain,'Items[0]'),
            block(sink,barrel+(locked?'':'{Items:['+item(id,done?6+id:2)+']}')),absent(sink,locked?'Items[0]':'Items[1]')].join(' ')
    ];
}

async function exercise({batch,until,n},baseline){
    const review=await inventoryPolicy(batch,baseline),observed=[];
    async function observe(stage,immediate=false){
        const conditions=lanes.flatMap(l=>stage==='ready'
            ?[l.input,l.output].map(p=>'if loaded '+pos(p)):checks(l,stage));
        const markers=conditions.map((_,i)=>'RF_AE_'+stage+'_'+i+'_OK');
        const commands=conditions.map((s,i)=>'execute '+s+' run say '+markers[i]);
        const all=out=>markers.every(m=>out.includes('[Server] '+m));
        if(immediate)assert.ok(all(await batch(commands)),stage+' inventory changed');
        else await until(commands,all,30000);
        if(stage!=='ready')observed.push(stage);
    }
    const ticks=async count=>{
        const time='time query gametime',tick=out=>Number(out.match(/The time is (\d+)/)?.[1]);
        const start=tick(await batch(time));
        assert.ok(Number.isSafeInteger(start));
        let elapsed;
        await until(time,out=>(elapsed=tick(out)-start)>=count);
        return elapsed;
    };
    if(!n)await batch(cells.map(({x,z})=>'forceload add '+[x,z,x+31,z+15].join(' ')));
    await observe('ready');
    if(!n){
        await batch(lanes.flatMap(build));
        await observe('empty');
        await batch(lanes.map(({id,feed})=>'data modify block '+pos(feed)+' Items set value ['+item(id,6+id)+']'));
        await observe('stocked');
        await batch(lanes.map(l=>set(l.power,air)));
        // Allow the grid's own energy buffer to run down before unlocking the drain.
        await ticks(100);
        await observe('disconnected',true);
        await batch(lanes.map(l=>set(l.lock,air)));
        await observe('blocked');
    }else await observe('reopened',true);
    const blockedTicks=await ticks(40);
    await observe('held',true);
    let reloadedChunks=0;
    if(!n){
        reloadedChunks=await reloadInventoryChunks(batch,until,true);
        await observe('reloaded',true);
    }else{
        // No replacement of interfaces, drive, cell or hoppers, and no second input.
        await batch(lanes.map(l=>set(l.power,powerId)));
        await observe('delivered');
        await ticks(25);
        await observe('stable',true);
    }
    assert.deepEqual(observed,stages[n]);
    const run={reopened:!!n,reloadedChunks,blockedTicks,observed,...review};
    if(baseline)return run;
    const {errors,hopperTransfers,joinedMachineTicks}=nums(await batch('regionforge status'));
    assert.deepEqual([errors,hopperTransfers,joinedMachineTicks],[0,0,0]);
    return {...run,errors,hopperTransfers,joinedMachineTicks};
}

// The saved 64-bit AE2 counts are two signed 32-bit halves in prismarine-nbt.
function smallLong(value){
    assert.ok(Array.isArray(value)&&value.length===2&&value[0]===0&&Number.isSafeInteger(value[1])&&value[1]>0);
    return value[1];
}

export function auditNetwork(save,n){
    const chunks=new Map();
    function at(p,id){
        const [x,y,z]=p,k=[x>>4,z>>4].join(',');
        if(!chunks.has(k))chunks.set(k,save.read('','region',x>>4,z>>4));
        const chunk=chunks.get(k),state=savedBlock(chunk,x,y,z);
        assert.equal(state.Name,id,pos(p));
        const found=chunk.block_entities.filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(found.length,id===air?0:1,pos(p));
        if(id===air)return;
        assert.equal(found[0].id,id,pos(p));
        if(id===hopper)assert.deepEqual([state.Properties.facing,state.Properties.enabled],['down','true']);
        return found[0];
    }
    const inventories=lanes.map(({id,feed,input,drive,power,output,drain,lock,sink})=>{
        at(power,n?powerId:air);
        at(lock,air);
        assert.deepEqual(at(feed,hopper).Items,[]);
        assert.deepEqual(at(drain,hopper).Items,[]);
        const from=at(input,port),to=at(output,port);
        assert.deepEqual([from.config,from.storage,to.storage],[undefined,undefined,undefined]);
        assert.equal(to.config.length,1);
        const {'#':amount,...filter}=to.config[0];
        assert.equal(smallLong(amount),2);
        assert.deepEqual(filter,key(id));
        const {item0,...others}=at(drive,driveId).inv;
        assert.deepEqual(others,Object.fromEntries(Array.from({length:9},(_,i)=>['item'+(i+1),{}])));
        assert.deepEqual([item0.id,item0.Count],[cell,1]);
        const {keys,amts,ic}=item0.tag??{};
        if(n)assert.deepEqual([keys,amts,ic],[undefined,undefined,undefined]);
        else {
            assert.equal(smallLong(ic),4+id);
            assert.ok(Array.isArray(keys)&&Array.isArray(amts)&&keys.length===1&&amts.length===1);
        }
        return {id,cell:item0.id,keys:keys??[],amounts:(amts??[]).map(smallLong),items:at(sink,barrel).Items};
    });
    let drops=0;
    for(const chunk of save.entityChunks())for(const e of chunk.Entities)
        if(e.id==='minecraft:item'&&(e.Item?.tag?.route||[paper,cell].includes(e.Item?.id)))drops++;
    const stored=inventories.flatMap(l=>l.amounts).reduce((sum,v)=>sum+v,0);
    const delivered=inventories.flatMap(l=>l.items).reduce((sum,s)=>sum+s.Count,0);
    const audit={stage:n?'delivered':'blocked',chunks:chunks.size,drops,stored,delivered,inventories};
    verifyAudit(audit,n);
    return audit;
}

async function run(folder,profile,mode='strict'){
    assert.ok(['baseline','strict'].includes(mode));
    assert.match(profile,/^[a-z0-9-]{1,30}$/);
    const root=fs.realpathSync(folder),baseline=mode==='baseline';
    const props=path.join(root,'server.properties'),logs=path.join(root,'test-results');
    const regular=file=>{const st=fs.lstatSync(file);assert.ok(st.isFile()&&st.nlink===1)};
    checkInventoryPack(root,baseline);
    regular(props);
    regular(path.join(root,'eula.txt'));
    if(fs.existsSync(logs))assert.ok(fs.lstatSync(logs).isDirectory());
    for(const suffix of ['.log','-1.log','.json'])
        assert.ok(!fs.existsSync(path.join(logs,'rf-aenetwork-'+profile+suffix)),'Use a fresh profile');
    const {openTestSave}=await import('./anvil.mjs');
    const original=fs.readFileSync(props);
    try{
        const {session,save,results}=lab(root,profile,mode,'aenetwork');
        for(let n=0;n<2;n++){
            await session(context=>exercise(context,baseline));
            checkInventoryPack(root,baseline);
            results.runs[n].audit=auditNetwork(openTestSave(root,results.world),n);
        }
        save();
    }finally{
        regular(props);
        fs.writeFileSync(props,original);
    }
}

if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)){
    const [folder,profile,mode,...extra]=process.argv.slice(2);
    assert.ok(folder&&profile&&!extra.length);
    if(folder==='compare'){
        assert.ok(mode);
        compare(...[profile,mode].map(file=>JSON.parse(fs.readFileSync(file,'utf8'))));
        console.log('PASS AE2 baseline and strict cell balances and final deliveries match');
    }else await run(folder,profile,mode);
}

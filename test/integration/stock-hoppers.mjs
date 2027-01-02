// Vanilla-only control. No probe registration or edits to the server's optimization policy.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {lab,nums} from './lab.mjs';
import {preflight} from './test-policy.mjs';
import {checkFixture} from './forge-matrix.mjs';
import {readFrozen} from './handoff-pages.mjs';
import {openTestSave} from './anvil.mjs';

const [dir,profile,...extra]=process.argv.slice(2);
assert.ok(!extra.length&&/^[a-z0-9-]+$/.test(profile||''));
const root=fs.realpathSync(dir),core='regionforge-1.20.1-0.5.9.jar';
const digest=crypto.createHash('sha256').update(fs.readFileSync(new URL('../../build/'+core,import.meta.url))).digest('hex');
function check(){
    preflight(root);
    assert.deepEqual(checkFixture(root,'v2-main',core,'regionforgeprobe.jar'),{[core]:digest});
}
const cells=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
const offsets=[2,4,6,8,10,12];
const lanes=offsets.flatMap(x=>offsets.map(z=>[x,z]));
const anchors='@e[type=minecraft:marker,tag=rf_stock_hopper]';
const each=command=>'execute at '+anchors+' run '+command;
const at=(x,y,z)=>'~'+x+' ~'+y+' ~'+z;
const gold=n=>'{Slot:0b,id:"minecraft:gold_nugget",Count:'+n+'b}';
const lock=offsets.map(x=>each('fill '+at(x-1,0,2)+' '+at(x-1,0,12)+' minecraft:redstone_block'));
// The four markers are addressed by one command so all 144 hoppers start on the same tick.
const unlock=each('fill ~1 ~ ~2 ~11 ~ ~12 minecraft:air replace minecraft:redstone_block');
const load=n=>lanes.map(([x,z])=>each('data merge block '+at(x,1,z)+' {Items:['+gold(n)+']}'));
const time='time query gametime';
const tick=out=>Number(out.match(/The time is (\d+)/)?.[1]);
const status='regionforge status';
const trace='regionforge handoffs';

async function setup(batch){
    await batch(cells.map(([x,z])=>'summon minecraft:marker '+x+' 79 '+z+' {Tags:["rf_stock_hopper"]}'));
    await batch(lock);
    await batch(lanes.flatMap(([x,z])=>[
        each('setblock '+at(x,-1,z)+' minecraft:barrel'),
        each('setblock '+at(x,1,z)+' minecraft:barrel'),
        each('setblock '+at(x,0,z)+' minecraft:hopper[facing=down,enabled=false]'),
        ...(z===12?[each('setblock '+at(x,-2,z+1)+' minecraft:stone'),
            each('setblock '+at(x,-1,z+1)+' minecraft:comparator[facing=north]')]:[])
    ]));
    await batch(load(8));
}

// Check every slot and the comparator output at stable boundaries. One match per lane per anchor.
async function verify(batch,source,output,locked,transfers){
    const barrel=(p,n)=>' if block '+p+' minecraft:barrel'+(n?
        ' if data block '+p+' Items['+gold(n)+'] unless data block '+p+' Items[1] unless data block '+p+' Items[0].tag'
        :' unless data block '+p+' Items[0]');
    const commands=lanes.map(([x,z],i)=>'execute at '+anchors+barrel(at(x,1,z),source)
        +' if block '+at(x,0,z)+' minecraft:hopper[enabled='+!locked+',facing=down] unless data block '+at(x,0,z)+' Items[0]'
        +barrel(at(x,-1,z),output)+(z===12?' if block '+at(x,-1,z+1)+' minecraft:comparator[facing=north]{OutputSignal:'+(output?1:0)+'}':'')
        +' run say RF_STOCK_OK_'+i);
    const out=await batch([...commands,status]);
    const hits=[...out.matchAll(/RF_STOCK_OK_(\d+)/g)].map(m=>+m[1]);
    for(const [index,position] of lanes.entries())
        assert.equal(hits.filter(v=>v===index).length,4,'Mismatched stock lane '+position);
    assert.match(out,/\bparallelHoppers=true\b/);
    const {hopperTicks,hopperTransfers,hopperPeak,hopperOwnerCalls,hopperBuffered,errors}=nums(out);
    assert.equal(errors,0);
    assert.equal(hopperTransfers,transfers);
    const result={source:144*source,moving:0,output:144*output,locked:locked?144:0,comparators:24,
        hopperTicks,hopperTransfers,hopperPeak,hopperOwnerCalls,hopperBuffered,errors};
    console.log('stock',JSON.stringify(result));
    return result;
}

// An ordinary push and pull share one successful tryMoveItems call. Recover its exact game
// tick from the remaining cooldown so a few ticks of console latency do not skew the cadence.
async function transfer(batch,until){
    const visits=[];
    await batch([trace+' start 256',unlock]);
    await until([time,'data get block -382 79 -382 TransferCooldown',status,time],out=>{
        const ticks=[...out.matchAll(/The time is (\d+)/g)].map(m=>+m[1]);
        if(ticks.length!==2||ticks[0]!==ticks[1])return false;
        const wave=nums(out).hopperTransfers/144;
        if(wave===visits.length)return false;
        assert.equal(wave,visits.length+1,'unexpected or incomplete wave');
        const left=Number(out.match(/has the following block data: (-?\d+)/)?.[1]);
        assert.ok(left>=1&&left<=8,'missing active cooldown');
        const when=ticks[0]+left-8;
        if(visits.length)assert.equal(when-visits.at(-1),8);
        visits.push(when);
        return wave===9;
    },25000);
    await batch(trace+' stop');
    const moved=await verify(batch,0,8,false,144*9);
    assert.ok(moved.hopperTicks>=moved.hopperTransfers&&moved.hopperPeak>=2);
    assert.ok(moved.hopperOwnerCalls>0&&moved.hopperBuffered>0);
    const {rows}=await readFrozen(batch);
    const notices=rows.filter(e=>e.phase==='hoppers'&&e.operation==='CONTAINER_CHANGED');
    assert.ok(notices.length&&notices.every(e=>e.dimension==='minecraft:overworld'&&e.targetThread==='Server thread'));
    const threads=[...new Set(notices.map(e=>e.sourceThread))];
    assert.ok(threads.length>=2);
    await batch(trace+' clear');
    return {...moved,arrivals:visits.slice(1),notices:notices.length,threads};
}

// Decode the stopped world's actual Anvil records, including empty intermediate inventories.
function audit(world){
    const save=openTestSave(root,world);
    let containers=0,comparators=0;
    for(const [x,z] of cells){
        const blocks=save.read('','region',x>>4,z>>4).block_entities;
        const find=(i,y,j,id)=>{
            const matches=blocks.filter(b=>b.x===x+i&&b.y===y&&b.z===z+j);
            assert.equal(matches.length,1);
            assert.equal(matches[0].id,'minecraft:'+id);
            return matches[0];
        };
        for(const [i,j] of lanes){
            assert.deepEqual(find(i,80,j,'barrel').Items,[]);
            assert.deepEqual(find(i,79,j,'hopper').Items,[]);
            assert.deepEqual(find(i,78,j,'barrel').Items,[{Slot:0,id:'minecraft:gold_nugget',Count:9}]);
            containers+=3;
            if(j===12){
                assert.equal(find(i,78,j+1,'comparator').OutputSignal,1);
                comparators++;
            }
        }
        const entities=save.read('','entities',x>>4,z>>4)?.Entities??[];
        assert.ok(!entities.some(e=>e.id==='minecraft:item'&&e.Item?.id==='minecraft:gold_nugget'));
    }
    return {containers,comparators};
}

async function exercise({n,batch,until}){
    if(!n)await batch(cells.map(([x,z])=>'forceload add '+x+' '+z));
    await until(cells.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_STOCK_READY_'+i),
        out=>cells.every((_,i)=>out.includes('RF_STOCK_READY_'+i)));
    if(!n)await setup(batch);
    await until(each('say RF_STOCK_ANCHOR'),out=>(out.match(/RF_STOCK_ANCHOR/g)||[]).length===4);
    if(n)return {reopened:true,final:await verify(batch,0,9,false,0)};
    const initial=await verify(batch,8,0,true,0);
    const moved=await transfer(batch,until);
    await batch(lock);
    await batch(load(1));
    const start=tick(await batch(time));
    await until(time,out=>tick(out)-start>=24);
    const locked=await verify(batch,1,8,true,144*9);
    await batch(unlock);
    await until(status,out=>nums(out).hopperTransfers>=144*11,15000);
    const final=await verify(batch,0,9,false,144*11);
    assert.ok(final.hopperOwnerCalls>moved.hopperOwnerCalls&&final.hopperBuffered>moved.hopperBuffered);
    return {initial,moved,locked,final};
}

check();
const props=path.join(root,'server.properties'),config=fs.lstatSync(props);
assert.ok(config.isFile()&&config.nlink===1);
const original=fs.readFileSync(props);
try{
    const {session,save,results}=lab(root,profile,'auto','stockhoppers');
    for(let n=0;n<2;n++){
        check();
        await session(exercise);
        results.runs[n].audit=audit(results.world);
    }
    save();
}finally{
    const current=fs.lstatSync(props);
    assert.ok(current.isFile()&&current.nlink===1);
    fs.writeFileSync(props,original);
}

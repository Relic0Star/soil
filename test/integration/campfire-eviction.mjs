// Drop A's last ticket. Return the held task either while A is absent or after A reloads.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {lab,nums} from './lab.mjs';
import {preflight} from './test-policy.mjs';
import {checkFixture} from './forge-matrix.mjs';
import {openTestSave} from './anvil.mjs';
import {savedBlock} from './saved-block.mjs';

const [dir,tag,option,...extra]=process.argv.slice(2), reload=option==='--reload';
assert.ok(dir && /^[a-z0-9-]{1,30}$/.test(tag??'') && (option===undefined||reload) && !extra.length,
    'node test/integration/campfire-eviction.mjs <v2-probe> <fresh tag> [--reload]');
const root=fs.realpathSync(dir), world='rf-campevict-'+tag;
const jars=['regionforge-1.20.1-0.5.9.jar','regionforgeprobe.jar'];
const hashes=Object.fromEntries(jars.map(j=>[j,createHash('sha256')
    .update(fs.readFileSync(new URL('../../build/'+j,import.meta.url))).digest('hex')]));
function check(){
    preflight(root);
    assert.deepEqual(checkFixture(root,'v2-probe',...jars),hashes);
}
function file(name){
    const f=path.join(root,name), st=fs.lstatSync(f);
    assert.ok(st.isFile() && st.nlink===1 && fs.realpathSync(f)===f);
    return f;
}
file('.regionforge-test-only');
check();
const properties=fs.readFileSync(file('server.properties')), eula=fs.readFileSync(file('eula.txt'));
assert.match(eula.toString(),/^eula=true\s*$/mi);
assert.ok(!fs.lstatSync(path.join(root,'test-results',world+'-1.log'),{throwIfNoEntry:false}),'Use a fresh tag');
const sites=[[-380,'chicken','cod',540],[388,'beef','porkchop',570]];
const at=x=>x+' 80 '+x;
const a=at(-380), b=at(388), status='regionforge status', time='time query gametime';
const absent='execute unless loaded '+a+' if loaded '+b+' run say RF_A_ABSENT';
const ready='execute if loaded '+a+' if loaded '+b+' if block -382 85 -382 air run say RF_BOTH_READY';
const progress=[0,3].map(slot=>'data get block '+a+' CookingTimes['+slot+']');
const read=s=>[...s.matchAll(/has the following block data: (\d+)\s*$/gm)].map(m=>Number(m[1]));
const tick=s=>Number(s.match(/The time is (\d+)/)?.[1]);
const served=([x,...foods])=>'execute positioned '+at(x)+' '+foods.slice(0,2).map(id=>
    'if entity @e[type=item,distance=..8,nbt={Item:{id:"minecraft:cooked_'+id+'",Count:1b}}]').join(' ')+' run say RF_SERVED_'+x;
function health(out){
    const s=nums(out);
    for(const k of ['errors','clockErrors','residentErrors','blockJobErrors','campfireRejected'])assert.equal(s[k],0,k);
    return s;
}

async function exercise({n,batch,until,wait,text}){
    const servedBoth=s=>sites.every(([x])=>s.includes('[Server] RF_SERVED_'+x));
    if(n){
        if(reload){
            await until(ready,s=>s.includes('[Server] RF_BOTH_READY'));
            await until(sites.map(served),servedBoth);
            const end=health(await batch(status));
            assert.deepEqual([end.campfireBound,end.campfireSteps,end.campfireActive,end.residentCount,
                end.clockPending,end.blockJobs,end.blockJobRetired],[0,0,0,0,0,0,0]);
            assert.doesNotMatch(text(),/RF_BLOCK_(?:RESULT|COMMIT)_unload/);
            return {steps:end.campfireSteps};
        }
        const start=tick(await until([absent,time],s=>s.includes('[Server] RF_A_ABSENT')));
        await batch('forceload add -380 -380');
        await until(ready,s=>s.includes('[Server] RF_BOTH_READY'));
        const out=await batch([...progress,time]), reopened=read(out), elapsed=tick(out)-start;
        assert.ok(reopened.length===2 && reopened[0]>=541 && reopened[0]<600 && reopened[0]-541<=elapsed);
        assert.equal(reopened[0]-reopened[1],10);
        await until(sites.map(served),servedBoth);
        const end=health(await until(status,s=>nums(s).campfireActive===0 && nums(s).residentCount===0));
        assert.deepEqual([end.campfireBound,end.campfireSteps,end.clockPending,end.blockJobs],[2,66,0,0]);
        assert.doesNotMatch(text(),/RF_BLOCK_(?:RESULT|COMMIT)_unload/);
        return {reopened,elapsed,steps:end.campfireSteps};
    }
    await batch(sites.map(([x])=>'forceload add '+x+' '+x));
    await until(ready,s=>s.includes('[Server] RF_BOTH_READY'));
    await batch(sites.map(([x])=>'fill '+[x-3,79,x-3,x+3,79,x+3].join(' ')+' glass'));
    const baseline=health(await batch(status));
    assert.deepEqual([baseline.clockPending,baseline.campfireActive,baseline.residentCount],[0,0,0]);
    const from=text().length;
    let frozen, first, last, reattached, releaseSample, releaseElapsed;
    try{
        const deadline=performance.now()+8500;
        await batch('rfclock arm');
        await wait('RF_CLOCK_HELD ',from,4000);
        await batch(sites.map(([x,f,g,t])=>'setblock '+at(x)+' campfire[lit=true]{CookingTimes:[I;'+t+',0,0,'+(t-10)+
            '],CookingTotalTimes:[I;600,0,0,600],Items:[{Slot:0b,Count:1b,id:"minecraft:'+f+'"},{Slot:3b,Count:1b,id:"minecraft:'+g+'"}]}'));
        await until(status,s=>nums(s).campfireActive===2 && nums(s).residentCount===2,2000);
        frozen=read(await batch(progress));
        assert.deepEqual(frozen,[541,531]);
        await until([served(sites[1]),status],s=>s.includes('[Server] RF_SERVED_388') &&
            nums(s).campfireActive===1 && nums(s).residentCount===1,deadline-performance.now());
        const before=await batch([...progress,status,'rfclock report','save-all flush']);
        assert.deepEqual(read(before),frozen);
        assert.match(before,/Saved the game/);
        assert.match(before,/held=true wrongOwner=false outcomes=\{\}/);
        const held=health(before);
        assert.deepEqual([held.campfireSteps,held.campfireActive,held.residentCount,held.clockPending],[37,1,1,1]);
        await batch(['rfblock add '+a+' unload 2400','forceload remove -380 -380']);
        await wait('RF_BLOCK_RESULT_unload_STALE_owner=true',from,deadline-performance.now());
        first=tick(await until([absent,time],s=>s.includes('[Server] RF_A_ABSENT'),deadline-performance.now()));
        const gone=await until([absent,time,status,'rfclock report'],s=>s.includes('[Server] RF_A_ABSENT') &&
            tick(s)>=first+5 && nums(s).campfireActive===0 && nums(s).residentCount===0,deadline-performance.now());
        last=tick(gone);
        const detached=health(gone);
        assert.match(gone,/held=true wrongOwner=false outcomes=\{\}/);
        assert.deepEqual([detached.blockJobs,detached.blockJobRetired,detached.clockPending,detached.clockBusy],[0,1,1,1]);
        if(reload){
            await batch('forceload add -380 -380');
            const open=await until([ready,status],s=>s.includes('[Server] RF_BOTH_READY') &&
                nums(s).campfireActive===1 && nums(s).residentCount===1,deadline-performance.now());
            assert.equal(health(open).campfireBound,4);
            const again=await until([...progress,status,'rfclock report'],
                s=>nums(s).campfireWaits>nums(open).campfireWaits,deadline-performance.now());
            reattached=read(again);
            assert.deepEqual(reattached,[542,532]);
            assert.match(again,/held=true wrongOwner=false outcomes=\{\}/);
            const current=health(again);
            assert.deepEqual([current.clockPending,current.clockBusy,current.campfireActive,current.residentCount,
                current.campfireSteps],[1,1,1,1,37]);
        }
        assert.ok(performance.now()<=deadline,'held control exceeded eviction budget');
    }finally{
        // Bracket the progress reads with game time even if a command batch spans ticks.
        releaseSample=await batch(reattached?[time,...progress,'rfclock release']:'rfclock release');
    }
    const released=await until([reload?ready:absent,status,'rfclock report'],s=>s.includes('slow=STALE') && nums(s).clockPending===0,2000);
    assert.ok(released.includes('[Server] '+(reload?'RF_BOTH_READY':'RF_A_ABSENT')));
    assert.match(released,/held=false wrongOwner=false outcomes=\{slow=STALE\}/);
    assert.equal(text().slice(from).split('RF_BLOCK_RESULT_unload_STALE_owner=true').length-1,1);
    assert.doesNotMatch(text().slice(from),/RF_BLOCK_COMMIT_unload/);
    health(released);
    if(reload){
        assert.deepEqual(read(releaseSample),reattached);
        const start=tick(releaseSample);
        const done=await until([...sites.map(served),...progress,time],s=>{
            const current=read(s);
            releaseElapsed=tick(s)-start;
            assert.ok(current.length===2 && current.every((v,i)=>v>=reattached[i] && v<=600 && v-reattached[i]<=releaseElapsed),
                'A advanced from '+reattached+' to '+current+' in '+releaseElapsed+' game ticks');
            return servedBoth(s);
        });
        assert.deepEqual(read(done),[600,600]);
    }
    const end=health(await until(status,s=>nums(s).campfireActive===0 && nums(s).residentCount===0));
    assert.deepEqual([end.clockSkipped-baseline.clockSkipped,end.clockCommitted-baseline.clockCommitted,
        end.campfireBound,end.campfireSteps,end.clockPending,end.blockJobs],[1,0,reload?5:3,reload?103:37,0,0]);
    return {frozen,first,last,reattached,releaseElapsed,blockOutcome:'STALE',taskOutcome:'STALE',steps:end.campfireSteps};
}

function verify(finished){
    const disk=openTestSave(root,world), entities=[];
    for(const chunk of disk.entityChunks())for(const e of chunk.Entities){
        if(e.id!=='minecraft:item')continue;
        assert.deepEqual(chunk.Position,[Math.floor(e.Pos[0]/16),Math.floor(e.Pos[2]/16)]);
        assert.ok(e.UUID.length===4 && e.UUID.every(Number.isInteger));
        entities.push(e);
    }
    assert.equal(entities.length,finished?4:2);
    const ids={};
    for(const [x,f,g] of sites){
        const c=disk.read('','region',x>>4,x>>4), done=x>0 || finished;
        const block=savedBlock(c,x,80,x);
        assert.deepEqual([block.Name,block.Properties.lit],['minecraft:campfire','true']);
        if(x<0)assert.equal(savedBlock(c,-382,85,-382).Name,'minecraft:air','stale commit changed A');
        const fires=c.block_entities.filter(v=>v.x===x && v.y===80 && v.z===x);
        assert.equal(fires.length,1);
        const fire=fires[0];
        assert.equal(fire.id,'minecraft:campfire');
        assert.deepEqual(fire.CookingTimes,done?[600,0,0,600]:[541,0,0,531]);
        assert.deepEqual(fire.CookingTotalTimes,[600,0,0,600]);
        assert.deepEqual(fire.Items,done?[]:[{Slot:0,id:'minecraft:'+f,Count:1},{Slot:3,id:'minecraft:'+g,Count:1}]);
        if(done)for(const food of [f,g]){
            const matches=entities.filter(e=>e.Item.id==='minecraft:cooked_'+food);
            assert.equal(matches.length,1);
            const e=matches[0];
            assert.ok(e.Item.Count===1 && Math.hypot(e.Pos[0]-x,e.Pos[1]-80,e.Pos[2]-x)<=8);
            ids[food]=e.UUID;
        }
    }
    assert.equal(new Set(Object.values(ids).map(id=>id.join(','))).size,entities.length);
    return ids;
}
try{
    const {session,save,results}=lab(root,tag,'probe','campevict');
    assert.deepEqual(results.sha256,hashes);
    for(let n=0;n<2;n++){
        await session(exercise);
        check();
        results.runs[n].saved=verify(reload||n===1);
    }
    for(const [food,id] of Object.entries(results.runs[0].saved))assert.deepEqual(results.runs[1].saved[food],id);
    save();
}finally{
    fs.writeFileSync(file('server.properties'),properties);
    assert.deepEqual(fs.readFileSync(file('server.properties')),properties);
    assert.deepEqual(fs.readFileSync(file('eula.txt')),eula);
}

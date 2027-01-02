// Pause the resident after publishing 599. Observe native drops and both stopped saves.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {openTestSave} from './anvil.mjs';
import {checkFixture} from './forge-matrix.mjs';
import {lab,nums} from './lab.mjs';
import {savedBlock} from './saved-block.mjs';
import {preflight} from './test-policy.mjs';

const [dir,profile,option,...extra]=process.argv.slice(2);
const extinguish=option==='--extinguish', withdraw=option==='--withdraw';
const adjacent=option==='--adjacent', barrel='-316 90 -380';
const unload=option==='--unload', rebind=option==='--rebind'||unload;
assert.ok(dir && /^[a-z0-9-]{1,30}$/.test(profile??'') && (option===undefined||extinguish||withdraw||rebind||adjacent) && !extra.length,
    'node test/integration/campfire-boundary.mjs <v2-probe> <fresh profile> [--extinguish|--withdraw|--rebind|--unload|--adjacent]');
const aOutputs=withdraw ? 12 : 15;
const root=fs.realpathSync(dir), file=name=>path.join(root,name), world='rf-campfirepulse-'+profile;
const jars=['regionforge-1.20.1-0.5.9.jar','regionforgeprobe.jar'];
const hashes=Object.fromEntries(jars.map(jar=>[jar,createHash('sha256')
    .update(fs.readFileSync(new URL('../../build/'+jar,import.meta.url))).digest('hex')]));
function check(){
    preflight(root);
    assert.deepEqual(checkFixture(root,'v2-probe',...jars),hashes);
}
function privateFile(name){
    const p=file(name), stat=fs.lstatSync(p);
    assert.ok(stat.isFile() && stat.nlink===1 && fs.realpathSync(p)===p,name);
    return p;
}
privateFile('.regionforge-test-only');
check();
const original=fs.readFileSync(privateFile('server.properties')), agreement=fs.readFileSync(privateFile('eula.txt'));
assert.match(agreement.toString(),/^eula=true\s*$/mi);
assert.ok(!fs.lstatSync(file('test-results/'+world+'-1.log'),{throwIfNoEntry:false}),'Use a fresh profile');

const fires=[
    {side:'A',x:-380,seed:[597,597,594,591],food:['cooked_beef','cooked_porkchop','cooked_chicken','cooked_cod']},
    {side:'B',x:388,seed:[588,588,585,582],food:['cooked_salmon','cooked_rabbit','cooked_mutton','baked_potato']}
];
const pos=x=>x+' 80 '+x;
const ready='execute '+fires.map(f=>'if loaded '+pos(f.x)).join(' ')+
    (adjacent?' if loaded '+barrel:'')+' run say RF_CAMP_LOADED';
const progress=(s,key)=>[s[key+'0'],s[key+'1'],s[key+'2'],s[key+'3']];
function rows(log,kind){
    const prefix='RF_CAMP_'+kind;
    return log.split(/\r?\n/).filter(line=>line===prefix||line.startsWith(prefix+' ')).map(line=>({
        ...Object.fromEntries([...line.matchAll(/(\w+)=(\S+)/g)].map(([,k,v])=>[k,v])),...nums(line)
    }));
}
function proof(log,observedMs){
    assert.doesNotMatch(log,/RF_CAMP_FAILED/);
    function one(kind){
        const records=rows(log,kind);
        assert.equal(records.length,1,kind);
        return records[0];
    }
    const {owner}=one('ARMED'), held=one('HELD'), release=one('RELEASE'), resumed=one('RESUMED');
    one('COMPLETE');
    assert.ok(owner>0 && held.worker>0 && held.worker!==owner && resumed.worker===held.worker);
    assert.match(held.thread,/^RegionForge-Clock-\d+$/);
    assert.equal(held.thread,resumed.thread);
    assert.ok(resumed.timeout===0 && resumed.ns>=release.ns && observedMs>=500);
    const samples=rows(log,'SAMPLE'), frames=rows(log,'FRAME'), drops=rows(log,'DROP');
    const off=extinguish ? one('EXTINGUISHED') : null, on=extinguish ? one('RELIT') : null;
    const removed=withdraw ? one('WITHDRAWN') : null;
    const rebound=rebind ? one('REBOUND') : null;
    const end=off?.ns??removed?.ns??rebound?.ns??release.ns;
    const frozen=samples.filter(s=>s.held===1 && s.a0===599 && s.ns<end);
    const first=frozen[0], last=frozen.at(-1);
    assert.ok(first && first.ns>=held.ns && last.ns-first.ns>=500_000_000 && last.bDrops===15,
        'Need 500 ms of owner observations at 599 and all four B drops during the hold');
    assert.ok(new Set(frozen.map(s=>s.b0)).size>=3,'B did not advance while A was at 599');
    const a=frames.find(f=>f.side==='A');
    assert.ok(a?.step===1 && a.progress===599 && a.worker===held.worker && a.ns<=held.ns);
    const concurrent=frames.filter(f=>f.ns>held.ns && f.ns<end);
    assert.ok(concurrent.length>=2 && concurrent.every(f=>f.side==='B' && f.worker!==held.worker));
    assert.ok(!frames.some(f=>f.side==='A' && f.ns>held.ns && f.ns<release.ns),'A published while held');
    for(const f of frames){
        assert.match(f.thread,/^RegionForge-Clock-\d+$/);
        assert.ok(f.worker>0 && f.worker!==owner);
    }
    if(extinguish){
        assert.ok(off.ns<release.ns && resumed.ns<on.ns);
        assert.ok(samples.some(s=>s.ns<release.ns && !s.lit && s.held===1 && s.a0<=593),'missing cooling during hold');
        assert.ok(samples.some(s=>s.ns>=resumed.ns && s.ns<on.ns && !s.lit && s.aMask===15),'no unlit sample after resume');
    }
    if(removed){
        const edited=samples.filter(s=>s.ns>=removed.ns && s.ns<release.ns);
        assert.ok(edited.length>=3 && edited[0].tick===removed.tick);
        for(const [i,s] of edited.entries()){
            assert.ok(s.held===1 && s.aMask===12 && !s.aDrops);
            assert.deepEqual(progress(s,'a'),i ? [599,599,597,594] : [599,599,596,593]);
        }
    }
    if(rebound){
        assert.equal(rebound.owner,owner);
        assert.equal(rebound.unload,unload ? 1 : 0);
        const edited=samples.filter(s=>s.ns>=rebound.ns && s.ns<release.ns);
        assert.ok(edited.length>=4 && edited[0].tick===rebound.tick && edited.at(-1).tick>=rebound.tick+3);
        for(const [i,s] of edited.entries()){
            assert.ok(s.held===1 && s.bDrops===15);
            assert.deepEqual(progress(s,'a'),i ? [600,600,597,594] : [599,599,596,593],'rebound tick '+s.tick);
            assert.deepEqual([s.aMask,s.aDrops],i ? [12,3] : [15,0]);
        }
    }
    for(const [i,s] of samples.entries()){
        const prev=samples[i-1];
        assert.ok(s.owner===owner && Number.isSafeInteger(s.tick) && Number.isSafeInteger(s.ns));
        if(prev)assert.ok(s.tick===prev.tick+1 && s.ns>prev.ns,'missing or duplicate owner sample');
        assert.equal(s.lit,extinguish && s.ns>=off.ns && s.ns<on.ns ? 0 : 1);
        if(s.ns>=first.ns && s.ns<end){
            assert.equal(s.held,1);
            assert.deepEqual(progress(s,'a'),[599,599,596,593],'A changed during the hold');
        }
        const kept=removed && s.ns>=removed.ns ? 12 : 15;
        if(s.ns<(on?.ns??resumed.ns))assert.equal(s.aMask,rebound && s.tick>rebound.tick ? 12 : kept,
            'unexpected A inventory before release or relight');
        for(const {side,seed} of fires){
            const key=side.toLowerCase(), mask=s[key+'Mask'], live=s[key+'Drops'];
            const expected=key==='a' ? kept : 15;
            assert.ok([15,12,8,0].includes(mask) && live===(expected^mask),'input/drop mismatch at tick '+s.tick);
            const before=prev ? progress(prev,key) : seed, now=progress(s,key);
            const active=(prev ? prev[key+'Mask'] : 15)&expected;
            assert.equal(mask&active,mask,'completed slot refilled');
            const deltas=[];
            for(let slot=0;slot<4;slot++){
                const bit=1<<slot, value=now[slot];
                assert.ok(Number.isInteger(value) && value>=0 && value<=600);
                if(!(active&bit)){assert.equal(value,before[slot]);continue}
                assert.equal(value===600,!(mask&bit),'slot and recipe boundary disagree');
                deltas.push(value-before[slot]);
            }
            if(!deltas.length)continue;
            assert.equal(new Set(deltas).size,1,'slots advanced out of sync at tick '+s.tick);
            // The console can change LIT after this tick's block entity visit and before END.
            const step=deltas[0];
            if(key==='a' && !s.lit && prev?.lit===0)assert.equal(step,-2,'unlit food did not cool');
            else assert.ok(step===0 || step===1 || (step===-2 && key==='a' && (!s.lit||prev?.lit===0)),
                'invalid progress at tick '+s.tick);
        }
    }
    assert.equal(drops.length,withdraw ? 6 : 8);
    assert.equal(new Set(drops.map(d=>d.uuid)).size,drops.length);
    for(const {side,food} of fires){
        const events=drops.filter(d=>d.side===side);
        assert.deepEqual(events.map(d=>d.slot),withdraw && side==='A' ? [2,3] : [0,1,2,3]);
        if(events.length===4)assert.ok(events[0].tick===events[1].tick && events[2].tick>events[1].tick);
        assert.ok(events.at(-1).tick>events.at(-2).tick);
        for(const d of events){
            assert.equal(d.id,'minecraft:'+food[d.slot]);
            assert.ok(d.count===1 && d.owns===1 && d.writer>0 && d.writer!==held.worker);
            const done=samples.find(s=>s[side.toLowerCase()+'Drops']&(1<<d.slot));
            assert.ok(done?.tick===d.tick && d.ns<=done.ns,'drop did not match live entity at END');
            if(side==='A' && rebound && d.slot<2)
                assert.ok(d.tick===rebound.tick+1 && d.ns>rebound.ns && d.ns<release.ns,'mistimed rebound '+d.id);
            else assert.ok(side==='B' ? d.ns>held.ns && d.ns<end : d.ns>=(on?.ns??resumed.ns),'mistimed '+d.id);
        }
    }
    assert.ok(samples.length>=6 && samples.slice(-6).every(s=>s.ns>=resumed.ns && s.aDrops===aOutputs && s.bDrops===15));
    return {extinguish,owner,held,release,resumed,off,on,removed,rebound,observedMs,sampledNs:last.ns-first.ns,frames,drops,samples};
}

function audit({drops,samples}){
    const disk=openTestSave(root,world), items=[];
    const blocks=fires.map(({side,x})=>{
        const chunk=disk.read('','region',x>>4,x>>4), block=savedBlock(chunk,x,80,x);
        assert.deepEqual([block.Name,block.Properties.lit],['minecraft:campfire','true']);
        const found=chunk.block_entities.filter(b=>b.x===x && b.y===80 && b.z===x);
        assert.equal(found.length,1);
        const b=found[0];
        assert.equal(b.id,'minecraft:campfire');
        assert.deepEqual(b.Items,[]);
        assert.deepEqual(b.CookingTimes,progress(samples.at(-1),side.toLowerCase()));
        assert.deepEqual(b.CookingTimes,withdraw && side==='A' ? [599,599,600,600] : [600,600,600,600]);
        assert.deepEqual(b.CookingTotalTimes,[600,600,600,600]);
        return {side,items:b.Items,progress:b.CookingTimes,total:b.CookingTotalTimes};
    });
    if(adjacent){
        const chunk=disk.read('','region',-316>>4,-380>>4);
        assert.equal(savedBlock(chunk,-316,90,-380).Name,'minecraft:barrel');
        const entries=chunk.block_entities.filter(b=>b.x===-316 && b.y===90 && b.z===-380);
        assert.equal(entries.length,1);
        assert.equal(entries[0].id,'minecraft:barrel');
        assert.deepEqual(entries[0].Items,[{Slot:0,id:'minecraft:emerald',Count:3}]);
        blocks.push({side:'C',items:entries[0].Items});
    }
    for(const chunk of disk.entityChunks())for(const e of chunk.Entities){
        if(e.id!=='minecraft:item')continue;
        const uuid=e.UUID.map(n=>(n>>>0).toString(16).padStart(8,'0')).join('');
        const drop=drops.find(d=>d.uuid.replaceAll('-','')===uuid);
        assert.ok(drop && drop.id===e.Item.id && e.Item.Count===1,'unexpected item in save');
        const {x}=fires.find(f=>f.side===drop.side);
        assert.ok(Math.hypot(e.Pos[0]-x,e.Pos[1]-80,e.Pos[2]-x)<=8,'drop outside campfire site');
        items.push({uuid,id:e.Item.id,count:e.Item.Count,side:drop.side});
    }
    assert.equal(items.length,drops.length);
    assert.equal(new Set(items.map(d=>d.uuid)).size,drops.length);
    return {blocks,items:items.sort((a,b)=>a.id.localeCompare(b.id))};
}

async function exercise({n,batch,until,wait,text,delay}){
    if(!n){
        const loads=fires.map(({x})=>'forceload add '+x+' '+x);
        if(adjacent)loads.push('forceload add -316 -380');
        await batch(loads);
    }
    await until(ready,out=>out.includes('[Server] RF_CAMP_LOADED'));
    let result={};
    if(!n){
        await batch(fires.map(({x})=>'fill '+[x-3,79,x-3,x+3,79,x+3].join(' ')+' minecraft:glass'));
        const start=text().length;
        await batch('rfcamp warm');
        await wait('RF_CAMP_WARM',start,6000);
        const initial=await until('regionforge status',out=>nums(out).clockPending===0,5000);
        assert.match(initial,/\bcampfireClocks=true\b/);
        assert.equal(nums(initial).campfireSteps,0);
        const empty='execute if block '+barrel+' minecraft:barrel unless data block '+barrel+' Items[0] run say RF_CAMP_EMPTY';
        if(adjacent){
            assert.match(initial,/\bblockEntityClocks=true\b/);
            assert.ok(nums(initial).workers>=2 && nums(initial).cellChunks===4);
            assert.match(await batch(['setblock '+barrel+' barrel',empty]),/\[Server\] RF_CAMP_EMPTY/);
        }
        const from=text().length;
        async function parked(){
            const out=await until(['regionforge status','regionforge regions',empty],s=>nums(s).clockParked===1,1800);
            assert.match(out,/\[Server\] RF_CAMP_EMPTY/);
            const cell=x=>{
                const lines=out.split(/\r?\n/).filter(l=>l.includes('minecraft:overworld cell=['+x+',-6] '));
                assert.equal(lines.length,1);
                return lines[0];
            };
            const home=cell(-6), neighbour=cell(-5), c=nums(neighbour), status=nums(out);
            assert.match(home,/busy=true .*cellActive=true .*cellParked=false/);
            assert.match(neighbour,/busy=false .*cellActive=true .*cellParked=true .*cellDraining=false/);
            assert.deepEqual([c.ticks,c.queued,c.cellSamples,c.cellBusyMS],[0,1,0,0]);
            assert.deepEqual([status.blockJobs,status.blockJobCommits],[1,0]);
            assert.doesNotMatch(text().slice(from),/^RF_BLOCK_(?:COMMIT|RESULT)_/m);
            return {busyMS:nums(home).cellBusyMS,waitMS:c.cellWaitMS,handoffs:status.clockHandoffs};
        }
        async function observe(test,ms,why){
            const start=performance.now();
            for(;;){
                const log=text().slice(from), elapsed=performance.now()-start;
                assert.doesNotMatch(log,/RF_CAMP_FAILED/);
                const samples=rows(log.slice(0,log.lastIndexOf('\n')+1),'SAMPLE');
                const early=samples.find(s=>s.aMask!==15 || s.aDrops!==0);
                assert.ok(!early,'A dropped food before release or relight at tick '+early?.tick);
                if(test(samples,elapsed))return elapsed;
                assert.ok(elapsed<ms,why);
                await delay(20);
            }
        }
        let observedMs, held, parkedFrom;
        try{
            await batch('rfcamp arm');
            await wait('RF_CAMP_HELD ',from,4000);
            if(adjacent){
                await batch('rfblock add '+barrel+' evictnear 3');
                held=await parked();
                parkedFrom=text().length;
            }
            observedMs=await observe((samples,ms)=>{
                const first=samples.find(s=>s.held===1 && s.a0===599), last=samples.at(-1);
                return first && last.held===1 && last.bDrops===15 && last.ns-first.ns>=500_000_000 && ms>=500;
            },5500,'B failed to finish while A was held at 599');
            if(adjacent){
                const after=await parked(), log=text().slice(parkedFrom);
                const window=rows(log.slice(0,log.lastIndexOf('\n')+1),'SAMPLE');
                assert.ok(after.busyMS>held.busyMS && after.waitMS>held.waitMS);
                assert.equal(after.handoffs,held.handoffs);
                assert.ok(window.length>=2 && window.every(s=>s.held===1 && s.a0===599));
                assert.ok(window[0].bDrops!==15 && window.at(-1).bDrops===15,'B must finish while C is parked');
                const frames=rows(log,'FRAME').filter(f=>f.side==='B' && f.ns>window[0].ns && f.ns<window.at(-1).ns);
                assert.ok(frames.some((f,i)=>i && frames[i-1].progress<f.progress && f.progress<600),
                    'B worker did not advance while C was parked');
                held={before:held,after,firstTick:window[0].tick,lastTick:window.at(-1).tick,frames:frames.length};
            }
            if(extinguish){
                await batch('rfcamp extinguish');
                await observe(s=>s.at(-1)?.lit===0 && s.at(-1).a0<=593,1800,'A did not cool while held');
            }
            if(withdraw){
                const [edit]=rows(await batch('rfcamp withdraw'),'WITHDRAWN');
                assert.ok(edit,'missing withdrawal');
                await wait('RF_CAMP_SAMPLE tick='+(edit.tick+2)+' ',from,2000);
            }
            if(rebind){
                const [edit]=rows(await batch(unload ? 'rfcamp unload' : 'rfcamp rebind'),'REBOUND');
                assert.ok(edit,'missing rebound');
                await wait('RF_CAMP_SAMPLE tick='+(edit.tick+3)+' ',from,2000);
                const next=rows(text().slice(from),'SAMPLE').find(s=>s.tick===edit.tick+1);
                assert.deepEqual([next?.held,next?.aMask,next?.aDrops],[1,12,3],'stale lease after '+option+' at tick '+(edit.tick+1));
            }
        }finally{
            await batch('rfcamp release');
        }
        await wait('RF_CAMP_RESUMED ',from,2500);
        if(extinguish){
            await observe(s=>s.at(-1)?.held===0 && s.at(-1).lit===0 && s.at(-1).ns>=rows(text().slice(from),'RESUMED')[0]?.ns,
                2000,'A did not stay unlit after resume');
            await batch('rfcamp relight');
        }
        await wait('RF_CAMP_COMPLETE',from,6500);
        await batch('regionforge status');
        result=proof(text().slice(from),observedMs);
        if(adjacent)result.adjacent=held;
    }
    const live=fires.map(({side,x,food})=>'execute positioned '+pos(x)+' if block '+pos(x)+' minecraft:campfire[lit=true] '+
        'unless data block '+pos(x)+' Items[] '+food.slice(withdraw && side==='A' ? 2 : 0).map(id=>'if entity @e[type=item,distance=..8,nbt={Item:{id:"minecraft:'+
        id+'",Count:1b}}]').join(' ')+' run say RF_CAMP_LIVE_'+side);
    await until(live,out=>fires.every(f=>out.includes('[Server] RF_CAMP_LIVE_'+f.side)),6000);
    if(adjacent)await until('execute if block '+barrel+' minecraft:barrel if data block '+barrel+
        ' Items[{Slot:0b,id:"minecraft:emerald",Count:3b}] unless data block '+barrel+' Items[1] run say RF_CAMP_DELIVERED',
        out=>out.includes('[Server] RF_CAMP_DELIVERED'),4000);
    const status=nums(await until('regionforge status',out=>{
        const s=nums(out);
        return s.clockPending===0 && s.campfireActive===0 && s.residentCount===0 && s.clockBusy===0;
    },4000));
    for(const key of ['errors','decodeErrors','modErrors','clockErrors','residentErrors','residentRejected','campfireRejected'])
        assert.equal(status[key],0,key);
    if(adjacent){
        assert.equal(status.blockJobs+status.blockJobErrors+status.blockJobRetired+status.blockJobRejected,0);
        assert.equal(status.clockParked+status.clockTurns+status.clockYielding,0);
        assert.equal(status.blockJobCommits,n ? 0 : 1);
        const events=text().split(/\r?\n/).filter(l=>/^RF_BLOCK_(RESULT|COMMIT)_/.test(l));
        assert.deepEqual(events,n ? [] : ['RF_BLOCK_COMMIT_evictnear_3_BarrelBlockEntity','RF_BLOCK_RESULT_evictnear_COMMITTED_owner=true']);
        if(!n)assert.ok(status.clockHandoffs>result.adjacent.after.handoffs &&
            text().indexOf(events[0])>text().indexOf('RF_CAMP_RELEASE '));
        result.blockJobCommits=status.blockJobCommits;
    }
    // Three intervals per fire. Relighting starts one more after vanilla's first hot tick.
    const reheating=!n && extinguish ? 598-Math.min(...result.samples.map(s=>s.a0)) : 0;
    assert.deepEqual([status.campfireBound,status.campfireSteps,status.campfireInvalid],
        n ? [0,0,0] : [extinguish ? 7 : 6,19+reheating,withdraw||extinguish||rebind ? 1 : 0]);
    return {...result,bound:status.campfireBound,steps:status.campfireSteps,invalid:status.campfireInvalid,
        pending:status.clockPending,active:status.campfireActive,residents:status.residentCount,busy:status.clockBusy};
}
try{
    const {session,results,save}=lab(root,profile,'probe','campfirepulse');
    assert.deepEqual(results.sha256,hashes);
    for(let i=0;i<2;i++){
        await session(exercise);
        check();
        results.runs[i].saved=audit(results.runs[0]);
    }
    assert.deepEqual(results.runs[1].saved,results.runs[0].saved);
    save();
}finally{
    fs.writeFileSync(privateFile('server.properties'),original);
    assert.deepEqual(fs.readFileSync(privateFile('server.properties')),original);
    assert.deepEqual(fs.readFileSync(privateFile('eula.txt')),agreement);
}

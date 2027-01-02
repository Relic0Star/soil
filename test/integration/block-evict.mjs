// Guarded probe fixture. An unload hook alone does not prove a chunk has left the cache.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {lab,nums} from './lab.mjs';
import {openTestSave} from './anvil.mjs';
import {planningFixture} from './inventory-pack.mjs';
import {verifyPolicy} from './forge-logistics.mjs';

const [dir,tag,...extra]=process.argv.slice(2);
assert.ok(dir && /^[a-z0-9-]{1,30}$/.test(tag??'') && !extra.length,
    'node test/integration/block-evict.mjs <v2-api> <fresh profile>');
const {root,verifyFiles}=planningFixture([dir,tag]), world='rf-evictclock-'+tag;
function input(name){
    const file=path.join(root,name),stat=fs.lstatSync(file);
    assert.ok(stat.isFile() && stat.nlink===1 && fs.realpathSync(file)===file,name);
    return file;
}
input('.regionforge-test-only');
verifyFiles();
const original=fs.readFileSync(input('server.properties')),agreement=fs.readFileSync(input('eula.txt'));
assert.match(agreement.toString(),/^eula=true\s*$/mi);
for(const suffix of ['.log','-1.log','.json'])
    assert.ok(!fs.lstatSync(path.join(root,'test-results',world+suffix),{throwIfNoEntry:false}),'use a fresh tag');

const a='-380 90 -380',near='-316 90 -380',far='388 90 388',nether='execute in minecraft:the_nether run ';
const sites=[['',a,[[0,3],[2,7]]],['',near,[[0,1]]],['',far,[[0,4]]],['DIM-1',a,[[0,5]]]];
const add=(at,id,n)=>'rfblock add '+at+' '+id+' '+n;
const result=(id,state='COMMITTED')=>'RF_BLOCK_RESULT_'+id+'_'+state+'_owner=true';
const status='regionforge status',observe='rfblock observe';
const time='time query gametime';
function gameTime(out){
    const tick=Number(out.match(/The time is (\d+)/)?.[1]);
    assert.ok(Number.isSafeInteger(tick),'missing game time');
    return tick;
}
const ready=sites.map(([dim,at],i)=>(dim?nether:'')+'execute if loaded '+at+' run say RF_READY_'+i+'_OK');
const loaded=s=>sites.every((_,i)=>s.includes('[Server] RF_READY_'+i+'_OK'));
const prefix='execute if loaded '+a+' if data block '+a+' Items[{Slot:2b,id:"minecraft:emerald",Count:7b}] ';
const stored=prefix+'unless data block '+a+' Items[{Slot:0b}] run say RF_RETAINED_OK';
function idle(s){
    return ['clockCells','clockPending','clockBusy','clockDraining','clockParked','clockTurns','clockYielding','residentCount','blockJobs']
        .every(k=>s[k]===0);
}
function guard(out){
    const [head,...rows]=out.split(/\r?\n/).filter(l=>l.includes('{"type":"compat'))
        .map(l=>JSON.parse(l.slice(l.indexOf('{"type":"compat'))));
    assert.deepEqual([head.type,head.mode,head.profile,head.liveGuard,head.entries,head.page,head.pages,head.nextPage],
        ['compat','auto','strict','unreviewed-mods',1,1,1,0]);
    const policy=rows.filter(r=>r.type==='compat_feature'),mods=rows.filter(r=>r.type==='compat_mod');
    verifyPolicy(policy,1,'strict');
    assert.deepEqual(mods.map(m=>m.id),['regionforgeprobe']);
    assert.deepEqual(mods[0].reviewed,[]);
    assert.equal(mods[0].legacyTrusted,false);
    assert.deepEqual(mods[0].blocked,policy.map(r=>r.feature));
    for(const row of policy)assert.deepEqual(row.blockedBy,['regionforgeprobe']);
    return policy.map(r=>r.feature);
}
function readback(log,phase,expected){
    const rows=log.split(/\r?\n/).filter(l=>l.startsWith('RF_EVICT_READ_'+phase+' '));
    assert.equal(rows.length,1,'expected one '+phase+' storage reply');
    const match=rows[0].trimEnd().match(/ last=(\d+) items=(\[.*\]) RF_READ_DONE$/);
    assert.ok(match,rows[0]);
    const last=Number(match[1]),items=JSON.parse(match[2]);
    assert.ok(Number.isSafeInteger(last));
    assert.deepEqual(items,expected);
    return {last,items};
}
function sample(out,dimension,x,z){
    const lines=out.split(/\r?\n/).filter(l=>l.includes('minecraft:'+dimension+' cell=['+x+','+z+'] '));
    assert.equal(lines.length,1);
    return lines[0];
}
function verifyRows(log){
    const rows=log.split(/\r?\n/).filter(l=>/^RF_BLOCK_(RESULT|COMMIT)_/.test(l));
    const commits={far:4,dimension:5,nested:7,evictnear:1,rebound:3};
    const expected=Object.entries(commits).flatMap(([id,n])=>[
        result(id),'RF_BLOCK_COMMIT_'+id+'_'+n+'_BarrelBlockEntity'
    ]);
    expected.push(result('stall','CANCELLED'),result('cancelled','CANCELLED'),
        result('timeroldunload','STALE'),result('late','STALE'),result('retired','UNLOADED'));
    assert.deepEqual(rows.slice().sort(),expected.sort(),'wrong identity, duplicate or missing delivery');
    return rows;
}
function verifyOrder(log){
    assert.doesNotMatch(log,/RF_EVICT_FAILED/);
    const order=Array.from(log.matchAll(/^RF_EVICT_(HELD|UNLOAD|RETICKET|LOAD|REPLACED|RELEASE|RETURNED|NEIGHBOUR|ENTERED)\b/gm),m=>m[1]);
    assert.deepEqual(order,['HELD','UNLOAD','RETICKET','LOAD','REPLACED','RELEASE','RETURNED','NEIGHBOUR','ENTERED']);
    return order;
}

async function exercise({n,batch,until,text,wait}){
    const start=text().length;
    const config=await batch([status,'regionforge compat report 1']);
    const blocked=guard(config);
    assert.match(config,/blockEntityClocks=true/);
    assert.match(config,/machines=false/);
    assert.match(config,/\bliveGuard=unreviewed-mods\b/);
    const safe=await batch(['regionforge safe','regionforge compat detail']);
    assert.match(safe,/\bmode=safe dimension=minecraft:overworld\b/);
    const initial=nums(safe);
    assert.ok(initial.workers>=2 && initial.cellChunks===4 && idle(initial));
    if(!n)await batch(['forceload add -380 -380','forceload add -316 -380',
        'forceload add 388 388',nether+'forceload add -380 -380']);
    await until(ready,loaded);
    if(n){
        await until(prefix+'if data block '+a+' Items[{Slot:0b,id:"minecraft:emerald",Count:3b}] run say RF_RETURN_OK',
            s=>s.includes('[Server] RF_RETURN_OK'));
        const s=nums(await batch(status));
        assert.ok(idle(s));
        assert.equal(s.blockJobCommits+s.blockJobRetired+s.blockJobErrors+s.blockJobRejected,0);
        assert.doesNotMatch(text(),/RF_BLOCK_(?:RESULT|COMMIT)_|RF_EVICT_/);
        return {blocked,reopened:true,replayed:0};
    }
    await batch(sites.map(([dim,at])=>(dim?nether:'')+'setblock '+at+' barrel'));
    let held;
    try{
        await batch(add(a,'stall',18));
        await wait('RF_BLOCK_HELD',start,5000);
        await wait('RF_BLOCK_WRONG_THREAD_REJECTED',start,5000);
        await batch([add(near,'cancelled',3),add(far,'far',4),nether+add(a,'dimension',5)]);
        for(const id of ['far','dimension'])await wait(result(id),start,6500);
        const out=await until([status,'regionforge regions'],s=>nums(s).clockBusy===1 && nums(s).clockParked===1,5000);
        const home=sample(out,'overworld',-6,-6),adjacent=sample(out,'overworld',-5,-6);
        const distant=sample(out,'overworld',6,6),other=sample(out,'the_nether',-6,-6);
        assert.match(home,/busy=true .*cellActive=true .*cellParked=false/);
        assert.match(adjacent,/busy=false .*cellActive=true .*cellParked=true/);
        const ticks=[home,adjacent,distant,other].map(l=>nums(l).ticks);
        assert.deepEqual(ticks,[1,0,4,5]);
        const s=nums(out);
        assert.ok(s.clockPeak>=2 && nums(adjacent).cellWaitMS>0);
        assert.deepEqual([s.blockJobs,s.blockJobCommits,s.residentSteps-initial.residentSteps],[2,2,10]);
        held={ticks,peak:s.clockPeak,waitMS:nums(adjacent).cellWaitMS};
        await batch(['rfblock cancel cancelled','rfblock cancel stall']);
        for(const id of ['cancelled','stall'])await wait(result(id,'CANCELLED'),start,3500);
        const cancelled=nums(await batch(status));
        assert.deepEqual([cancelled.blockJobs,cancelled.clockParked,cancelled.clockTurns,
            cancelled.clockBusy,cancelled.clockDraining],[0,0,0,1,0]);
    }finally{await batch('rfblock release')}
    await until(status,s=>idle(nums(s)) && nums(s).residentStale===initial.residentStale+1,5000);
    const checkpoint=await batch(['save-all flush',observe]);
    assert.match(checkpoint,/Saved the game/);
    assert.match(checkpoint,/RF_EVICT_ARMED tick=\d+/);
    await wait('RF_READ_DONE',start,10000);
    const before=readback(text().slice(start),'ARMED',[]);
    await batch(add(a,'nested',7));
    await wait(result('nested'),start,5000);
    await until(stored,s=>s.includes('[Server] RF_RETAINED_OK'));
    const steps=nums(await batch(status)).residentSteps;
    await batch(add(a,'timeroldunload',72000));
    await until(status,s=>nums(s).blockJobs===1 && nums(s).residentSteps>=steps+2,5000);
    const watch=(lines,condition,ms)=>until(lines,out=>{
        const log=text().slice(start);
        assert.doesNotMatch(log,/RF_EVICT_FAILED/);
        return condition(out,log);
    },ms);
    function blockedCell(out){
        const line=sample(out,'overworld',-6,-6);
        assert.match(line,/busy=true .*cellActive=true .*cellParked=false .*cellDraining=false/);
        const state=nums(line);
        assert.ok(state.cellBusyMS>0);
        return state;
    }
    let revokedAt,notTickingAt,cold,absentAgain,after,pending,rebound,neighbour;
    try{
        await batch(add(a,'late',1));
        await watch(status,(out,log)=>log.includes('RF_EVICT_HELD') && nums(out).blockJobs===2,5000);
        const occupied=blockedCell(await batch('regionforge regions'));
        const withdrawal=text().length;
        revokedAt=gameTime(await batch(['forceload remove -316 -380','forceload remove -380 -380',time]));
        notTickingAt=gameTime(await watch(['execute unless loaded '+a+' run say RF_NOT_TICKING',time],
            out=>out.includes('[Server] RF_NOT_TICKING'),40000));
        await watch(time,()=>['RF_EVICT_UNLOAD tick=',result('timeroldunload','STALE'),result('late','STALE')]
            .every(marker=>text().includes(marker,withdrawal)),40000);
        const absent=await watch(observe,s=>s.includes('RF_EVICT_ABSENT tick='),10000);
        cold=nums(absent).tick;
        assert.ok(Number.isSafeInteger(cold));
        absentAgain=await watch(observe,s=>s.includes('RF_EVICT_ABSENT tick=') && nums(s).tick>=cold+4,5000);
        await watch(time,()=>text().includes('RF_READ_DONE',withdrawal),10000);
        after=readback(text().slice(withdrawal),'ABSENT',[{Slot:2,Count:7,id:'minecraft:emerald'}]);
        assert.ok(revokedAt<=notTickingAt && notTickingAt<=cold);
        assert.ok(before.last<after.last && after.last<=cold,'missing post-checkpoint save before re-ticket');
        assert.match(await batch(['rfblock reticket','forceload add -380 -380']),/RF_EVICT_RETICKET\b/);
        // Inspect the existing map before any data command can materialize a pending block entity.
        await watch(observe,s=>s.includes('RF_EVICT_REPLACED tick='),15000);
        await watch(stored,s=>s.includes('[Server] RF_RETAINED_OK'));
        await batch(['rfblock retired',add(a,'rebound',3),'forceload add -316 -380']);
        const alone=nums(await watch(status,(_,log)=>log.includes(result('retired','UNLOADED')),5000));
        assert.deepEqual([alone.clockBusy,alone.blockJobs,alone.residentCount,
            alone.blockJobCommits,alone.blockJobRetired],[1,1,1,3,4]);
        await watch(ready,loaded,15000);
        await batch(add(near,'evictnear',1));
        const parked=await watch([status,'regionforge regions'],out=>nums(out).clockParked===1,5000);
        pending=nums(parked);
        assert.deepEqual([pending.clockBusy,pending.clockTurns,pending.blockJobs,pending.residentCount,
            pending.residentSteps-alone.residentSteps],[1,0,2,2,0]);
        const adjacent=sample(parked,'overworld',-5,-6);
        assert.match(adjacent,/busy=false .*cellActive=true .*cellParked=true .*cellDraining=false/);
        neighbour=nums(adjacent);
        assert.ok(neighbour.ticks===0 && neighbour.cellWaitMS>0);
        rebound=blockedCell(parked);
        assert.equal(rebound.ticks,occupied.ticks);
        assert.ok(rebound.cellBusyMS>occupied.cellBusyMS);
        assert.doesNotMatch(text().slice(start),/RF_EVICT_(?:RETURNED|NEIGHBOUR|ENTERED)|RF_BLOCK_(?:RESULT|COMMIT)_(?:evictnear|rebound)_/);
    }finally{await batch('rfblock unblock')}
    await watch(time,(_,log)=>log.includes(result('rebound')),5000);
    await until(ready,loaded);
    const end=nums(await until(status,s=>idle(nums(s)),5000));
    const log=text().slice(start), order=verifyOrder(log), rows=verifyRows(log);
    assert.equal(end.blockJobErrors+end.blockJobRejected+end.residentErrors+end.clockErrors+end.errors,0);
    assert.deepEqual([end.blockJobCommits,end.blockJobRetired],[5,4]);
    assert.deepEqual([end.residentStale-pending.residentStale,end.residentSteps-pending.residentSteps,
        end.clockHandoffs-pending.clockHandoffs],[1,4,2]);
    // The retired operation's pulse still counts, but its result is discarded.
    const regions=await batch('regionforge regions'), final=nums(sample(regions,'overworld',-6,-6));
    const neighbourPulses=nums(sample(regions,'overworld',-5,-6)).ticks-neighbour.ticks;
    assert.equal(neighbourPulses,1);
    assert.equal(final.ticks-rebound.ticks,4);
    assert.ok(final.maxMS>=rebound.cellBusyMS);
    const events=Array.from(log.matchAll(/^RF_EVICT_(ARMED|UNLOAD|REPLACED) tick=(\d+)\r?$/gm),m=>[m[1],+m[2]]);
    assert.deepEqual(events.map(e=>e[0]),['ARMED','UNLOAD','REPLACED']);
    assert.ok(before.last<=events[0][1] && events[0][1]<events[1][1] && events[1][1]<=cold && cold+4<=nums(absentAgain).tick &&
        nums(absentAgain).tick<=events[2][1]);
    return {blocked,held,before,after,events,revokedAt,notTickingAt,cold,stillAbsent:nums(absentAgain).tick,rows,
        order,staleBeforeRelease:pending.residentStale,staleAfterRelease:end.residentStale,
        neighbourWaitMS:neighbour.cellWaitMS,neighbourPulses,handoffsAfterRelease:end.clockHandoffs-pending.clockHandoffs,
        pulsesAfterRelease:final.ticks-rebound.ticks,appliedSteps:end.residentSteps-pending.residentSteps,
        committed:end.blockJobCommits,retired:end.blockJobRetired};
}

function audit(){
    const disk=openTestSave(root,world);
    return sites.map(([dim,at,slots])=>{
        const [x,y,z]=at.split(' ').map(Number);
        const c=disk.read(dim,'region',x>>4,z>>4);
        assert.deepEqual([c.xPos,c.zPos],[x>>4,z>>4]);
        const crates=c.block_entities.filter(e=>e.id==='minecraft:barrel'&&e.x===x&&e.y===y&&e.z===z);
        assert.equal(crates.length,1);
        assert.deepEqual(crates[0].Items,slots.map(([Slot,Count])=>({Slot,Count,id:'minecraft:emerald'})));
        const last=c.LastUpdate[0]*2**32+(c.LastUpdate[1]>>>0);
        assert.ok(Number.isSafeInteger(last));
        return {dim,at,items:crates[0].Items,last};
    });
}

let record;
try{
    const {session,save,results}=lab(root,tag,'safe','evictclock');
    assert.equal(results.world,world);
    verifyFiles(results.sha256);
    for(let n=0;n<2;n++){
        let transcript;
        await session(async ctx=>{
            transcript=ctx.text;
            const run=await exercise(ctx);
            run.beforeFlushTick=gameTime(await ctx.batch(time));
            return run;
        });
        verifyFiles();
        const log=transcript();
        if(n)assert.doesNotMatch(log,/^RF_BLOCK_(?:RESULT|COMMIT)_|^RF_EVICT_/m);
        else {
            assert.deepEqual(verifyRows(log),results.runs[0].rows);
            verifyOrder(log);
            assert.equal((log.match(/^RF_EVICT_READ_/gm)??[]).length,2);
        }
        results.runs[n].barrels=audit();
    }
    const [first,restart]=results.runs;
    assert.ok(first.after.last<first.beforeFlushTick && first.barrels[0].last>first.after.last);
    for(const [i,barrel] of first.barrels.entries()){
        const next=restart.barrels[i];
        assert.ok(next.last>=barrel.last,'chunk save timestamp regressed at '+barrel.at);
        assert.deepEqual(next.items,barrel.items);
    }
    record=save;
}finally{
    fs.writeFileSync(input('server.properties'),original);
    assert.deepEqual(fs.readFileSync(input('server.properties')),original);
    assert.deepEqual(fs.readFileSync(input('eula.txt')),agreement);
}
record();

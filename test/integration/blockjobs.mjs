// Bind only detached, opt-in work. The original machine must stay on its owner.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {openTestSave} from './anvil.mjs';
import {lab,nums} from './lab.mjs';

const [dir,profile,mode='guard']=process.argv.slice(2);
assert.ok(['create','guard','disabled','lifecycle','crossclock'].includes(mode));
const {session,save,results}=lab(dir,profile,mode,'blockjobs');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const create=mode==='create', cross=mode==='crossclock';
assert.equal(results.mods.length,create?10:2);
const a='-380 90 -380', b='388 90 388', c='-380 90 388';
const other='execute in minecraft:the_nether run ';
const add=(at,id,n)=>'rfblock add '+at+' '+id+' '+n;
const place='setblock '+a+' '+(create?'create:creative_motor[facing=east]':'barrel');
const result=(id,state='COMMITTED')=>'RF_BLOCK_RESULT_'+id+'_'+state+'_owner=true';
const status='regionforge status';
const items=(pos,counts,marker)=>'execute '+counts.map((n,i)=>
    'if data block '+pos+' Items[{Slot:'+i+'b,id:"minecraft:emerald",Count:'+n+'b}]').join(' ')+' run say RF_B_'+marker;
const drive=[
    'execute store result score motor rf_drive run data get block '+a+' Speed 1',
    'execute store result score shaft rf_drive run data get block -379 90 -380 Speed 1',
    'execute if score motor rf_drive = shaft rf_drive unless score motor rf_drive matches 0 run say RF_B_TARGET'
];
const verify=[items(b,[8,4,3],'FAR'),other+items(b,[5],'DIM'),
    ...(create?drive:[items(a,[6,7],'TARGET')])];
const checked=out=>['TARGET','FAR','DIM'].every(k=>out.includes('[Server] RF_B_'+k));
const freshBarrels=[a,b].map(pos=>'execute unless data block '+pos+' Items[{Slot:1b}] run '+items(pos,[3],'FRESH'));
const freshOnly=out=>(out.match(/\[Server\] RF_B_FRESH/g)??[]).length===2;
const near='-316 90 -380';
const empty=(at,marker)=>'execute if block '+at+' minecraft:barrel unless data block '+at+' Items[0] run say RF_B_'+marker;
const crossVerify=[items(a,[3],'TARGET'),empty(near,'FAR'),other+items(a,[5],'DIM')];
await session(async({batch,until,wait,text})=>{
    const start=text().length;
    await batch(cross?['forceload add -380 -380','forceload add -316 -380',other+'forceload add -380 -380']:
        ['forceload add -380 -380','forceload add 388 388','forceload add -380 388',other+'forceload add 388 388']);
    await until(['execute if loaded '+a+' if loaded '+(cross?near:b+' if loaded '+c)+' run say RF_B_READY',
        other+'execute if loaded '+(cross?a:b)+' run say RF_B_NETHER'],s=>s.includes('[Server] RF_B_READY')&&s.includes('[Server] RF_B_NETHER'));
    const initial=await batch([status,'regionforge compat']);
    assert.match(initial,/feature=machines blockedBy=\S*regionforgeprobe/);
    assert.match(initial,/machines=false/);
    assert.match(initial,/entityClocks=true/);
    await batch(cross?[place,'setblock '+near+' barrel',other+place]:
        [place,'setblock '+b+' barrel','setblock '+c+' barrel',other+'setblock '+b+' barrel']);
    if(mode==='disabled'){
        assert.match(initial,/blockEntityClocks=false/);
        await batch([add(a,'disabled',4),add(b,'timerdisabled',2)]);
        for(const id of ['disabled','timerdisabled'])await wait(result(id,'STOPPED'),start,4000);
        const s=nums(await batch(status));
        assert.equal(s.blockJobs+s.blockJobCommits+s.blockJobErrors+s.blockJobRetired,0);
        return {stopped:2,entityClocks:true};
    }
    assert.match(initial,/blockEntityClocks=true/);
    if(create){
        await batch(['scoreboard objectives add rf_drive dummy','setblock -379 90 -380 create:shaft[axis=x]']);
        await until(drive,out=>out.includes('[Server] RF_B_TARGET'));
    }else await batch('regionforge safe');
    if(cross){
        const {workers,cellChunks,residentSteps,residentStale}=nums(initial);
        assert.ok(workers>=2 && cellChunks===4);
        const regions='regionforge regions';
        const cell=(out,dimension,x)=>{
            const key='minecraft:'+dimension+' cell=['+x+',-6] ';
            const lines=out.split(/\r?\n/).filter(line=>line.includes(key));
            assert.equal(lines.length,1,key);
            return lines[0];
        };
        let held;
        try{
            await batch(add(a,'stall',18));
            await wait('RF_BLOCK_HELD',start,5000);
            await batch([add(near,'far',2),other+add(a,'dimension',5)]);
            await wait(result('dimension'),start,5000);
            const out=await until([status,regions,empty(a,'TARGET'),...crossVerify.slice(1)],s=>
                checked(s)&&nums(s).clockBusy===1&&nums(s).clockParked===1,5000);
            const home=cell(out,'overworld',-6), neighbour=cell(out,'overworld',-5), nether=cell(out,'the_nether',-6);
            assert.match(home,/busy=true .*cellActive=true .*cellParked=false/);
            assert.match(neighbour,/busy=false .*cellActive=true .*cellParked=true/);
            assert.match(nether,/busy=false .*cellActive=false .*cellParked=false/);
            const h=nums(out), busy=nums(home), parked=nums(neighbour), done=nums(nether);
            assert.deepEqual([busy.ticks,parked.ticks,parked.cellSamples,parked.cellBusyMS,done.ticks],[1,0,0,0,5]);
            assert.ok(busy.cellBusyMS>0 && parked.cellWaitMS>0 && h.clockPeak>=2);
            assert.deepEqual([h.blockJobs,h.blockJobCommits,h.residentSteps-residentSteps],[2,1,6]);
            held={clockPeak:h.clockPeak,busyMS:busy.cellBusyMS,waitMS:parked.cellWaitMS,netherTicks:done.ticks};
            const off=await batch(['regionforge off',add(a,'whileoff',1),status,regions]);
            for(const id of ['stall','far','whileoff'])assert.ok(off.includes(result(id,'STOPPED')),id);
            assert.match(off,/independent=false /);
            assert.doesNotMatch(off,/cell=\[/);
            const stopped=nums(off);
            assert.equal(stopped.blockJobs+stopped.residentCount+stopped.clockPending+stopped.clockParked+stopped.clockTurns,0);
            assert.deepEqual([stopped.clockBusy,stopped.clockDraining],[1,1]);
            // Both replacements must remain idle until the original worker releases this cell.
            for(const id of ['interim','rebound']){
                const rebound=await batch(['regionforge safe',add(a,id,3),status,regions]);
                const fresh=cell(rebound,'overworld',-6), n=nums(rebound);
                assert.match(fresh,/ticks=0 queued=1 busy=false .*cellActive=true/);
                assert.match(fresh,/\bcellDraining=true\b/);
                assert.deepEqual([nums(fresh).cellSamples,nums(fresh).cellBusyMS],[0,0]);
                assert.deepEqual([n.clockBusy,n.clockDraining,n.blockJobs,n.blockJobCommits,
                    n.residentSteps-residentSteps,n.residentStale-residentStale],[1,1,1,1,6,0],id);
                if(id==='interim'){
                    const again=await batch(['regionforge off',status,regions]);
                    assert.ok(again.includes(result(id,'STOPPED')));
                    assert.doesNotMatch(again,/cell=\[/);
                    const pending=nums(again);
                    assert.deepEqual([pending.clockBusy,pending.clockDraining,pending.blockJobs,
                        pending.residentCount,pending.clockPending,pending.clockParked,pending.clockTurns],[1,1,0,0,0,0,0]);
                }
            }
        }finally{await batch('rfblock release')}
        await wait(result('rebound'),start,5000);
        const out=await until([status,regions,...crossVerify],s=>checked(s)&&nums(s).clockCells===0,5000);
        const s=nums(out), final=cell(out,'overworld',-6);
        assert.match(final,/ticks=3 queued=0 busy=false .*cellActive=false .*cellParked=false/);
        assert.match(final,/\bcellDraining=false\b/);
        assert.equal(s.clockDraining,0);
        assert.equal(s.blockJobs+s.residentCount+s.clockBusy+s.clockPending+s.clockParked+s.clockTurns+s.clockYielding,0);
        assert.equal(s.blockJobErrors+s.blockJobRejected+s.residentErrors+s.clockErrors+s.errors,0);
        assert.deepEqual([s.blockJobCommits,s.residentSteps-residentSteps,s.residentStale-residentStale],[2,9,1]);
        const rows=text().slice(start).split(/\r?\n/).filter(line=>/^RF_BLOCK_(RESULT|COMMIT)_/.test(line));
        assert.deepEqual(rows.slice().sort(),[result('dimension'),result('rebound'),result('stall','STOPPED'),
            result('far','STOPPED'),result('whileoff','STOPPED'),result('interim','STOPPED'),
            'RF_BLOCK_COMMIT_dimension_5_BarrelBlockEntity',
            'RF_BLOCK_COMMIT_rebound_3_BarrelBlockEntity'].sort());
        return {workers,held,rows,reboundTicks:nums(final).ticks,staleReturns:s.residentStale-residentStale,
            blockJobCommits:s.blockJobCommits,clockCells:s.clockCells,clockParked:s.clockParked,clockTurns:s.clockTurns};
    }
    if(mode==='lifecycle'){
        await batch(['rfblock lifecycle '+a+' false','rfblock lifecycle '+b+' true']);
        const s=nums(await until(status,out=>{
            const n=nums(out);
            return n.blockJobs+n.residentCount+n.clockPending+n.clockBusy===0;
        },5000));
        const rows=text().slice(start).split(/\r?\n/).filter(line=>/^RF_BLOCK_(RESULT|COMMIT)_/.test(line));
        const expected=['rebind','unload'].flatMap(kind=>[
            result('timerold'+kind,'STALE'),result('timerfresh'+kind),
            'RF_BLOCK_COMMIT_timerfresh'+kind+'_3_BarrelBlockEntity'
        ]);
        assert.deepEqual(rows.sort(),expected.sort());
        assert.deepEqual([s.blockJobCommits,s.blockJobRetired,s.blockJobRejected,s.blockJobErrors,
            s.residentErrors,s.clockErrors,s.errors],[2,2,0,0,0,0,0]);
        assert.ok(freshOnly(await batch(freshBarrels)));
        return {rows,blockJobs:s.blockJobs,residentCount:s.residentCount,clockPending:s.clockPending,clockBusy:s.clockBusy};
    }
    await batch(add(a,'stall',18));
    await wait('RF_BLOCK_HELD',start,5000);
    let held;
    try{
        await wait('RF_BLOCK_WRONG_THREAD_REJECTED',start,5000);
        await batch([add(b,'far',8),add(b,'timerchain',4),other+add(b,'dimension',5)]);
        for(const id of ['far','timerchain','nested','dimension'])await wait(result(id),start,5000);
        await batch('save-all flush');
        held=nums(await batch(status));
        assert.deepEqual([held.blockJobs,held.blockJobCommits],[1,4]);
        await batch(['setblock '+a+' air',place,'rfblock retired']);
        await wait(result('stall','STALE'),start,5000);
        await wait(result('retired','UNLOADED'),start,5000);
        assert.equal(nums(await batch(status)).blockJobs,0);
    }finally{await batch('rfblock release')}
    await until(status,s=>nums(s).residentStale>=1,5000);
    await batch([add(a,'rebound',6),add(a,'timercheck',7),add(b,'cancelled',240),'rfblock cancel cancelled']);
    await wait(result('cancelled','CANCELLED'),start,5000);
    for(const id of ['rebound','timercheck'])await wait(result(id),start,5000);
    await until(verify,checked,6000);
    await batch([add(a,'badstep',8),add(b,'badcommit',3)]);
    for(const id of ['badstep','badcommit'])await wait(result(id,'THREW'),start,5000);
    await batch([add(a,'switch',300),'regionforge off',add(b,'whileoff',8),'regionforge auto']);
    for(const id of ['switch','whileoff'])await wait(result(id,'STOPPED'),start,5000);
    await batch([add(c,'unload',2400),'forceload remove -380 388']);
    await wait(result('unload','STALE'),start,40000);
    await until(verify,checked,6000);
    const s=nums(await batch(status));
    assert.deepEqual([s.blockJobs,s.blockJobCommits,s.blockJobRetired,s.blockJobErrors,s.blockJobRejected],[0,6,3,2,0]);
    const log=text().slice(start);
    const outcomes=Object.fromEntries([...log.matchAll(/RF_BLOCK_RESULT_([a-z]+)_([A-Z]+)_owner=true/g)].map(m=>[m[1],m[2]]));
    const commits=[...log.matchAll(/RF_BLOCK_COMMIT_([a-z]+)_(\d+)_(\w+)/g)].map(m=>[m[1],+m[2],m[3]]);
    assert.equal(commits.length,6);
    assert.equal(Object.keys(outcomes).length,14);
    assert.equal((log.match(/RF_BLOCK_RESULT_/g)||[]).length,14);
    assert.ok(!log.includes('_owner=false'));
    assert.ok(!log.includes('RF_BLOCK_COMMIT_stall'));
    if(create)assert.match(commits.find(c=>c[0]==='rebound')[2],/MotorBlockEntity$/);
    return {heldCommits:held.blockJobCommits,offOwnerRejected:true,commits,outcomes,
            retired:s.blockJobRetired,errors:s.blockJobErrors,staleReturns:s.residentStale};
});
if(mode==='lifecycle'||cross){
    function savedBarrels(){
        const save=openTestSave(fs.realpathSync(dir),results.world);
        const sites=cross?[['',a,3],['',near,0],['DIM-1',a,5]]:[['',a,3],['',b,3]];
        let total=0;
        for(const [dimension,at,count] of sites){
            const [x,y,z]=at.split(' ').map(Number);
            const found=save.read(dimension,'region',x>>4,z>>4).block_entities
                .filter(e=>e.id==='minecraft:barrel'&&e.x===x&&e.y===y&&e.z===z);
            assert.equal(found.length,1);
            assert.deepEqual(found[0].Items,count?[{Slot:0,id:'minecraft:emerald',Count:count}]:[]);
            total+=count;
        }
        return total;
    }
    results.runs[0].emeralds=savedBarrels();
    await session(async({batch,until,text})=>{
        if(cross)await until(crossVerify,checked);
        else await until(freshBarrels,freshOnly);
        const s=nums(await batch(status));
        assert.equal(s.blockJobs+s.blockJobCommits+s.blockJobRetired+s.blockJobErrors,0);
        assert.doesNotMatch(text(),/RF_BLOCK_(?:RESULT|COMMIT)_/);
        return {reopened:true,replayed:0};
    });
    results.runs[1].emeralds=savedBarrels();
}else if(mode==='guard'||create)await session(async({batch,until})=>{
    await until(verify,checked,40000);
    const s=nums(await batch(status));
    assert.equal(s.blockJobs+s.blockJobCommits+s.blockJobErrors,0);
    return {reopened:true,replayed:0,emeralds:create?20:33,drive:create};
});
save();

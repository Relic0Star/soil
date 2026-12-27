// Bind only detached, opt-in work. The original machine must stay on its owner.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';

const [dir,profile,mode='guard']=process.argv.slice(2);
assert.ok(['create','guard','disabled'].includes(mode));
const {session,save,results}=lab(dir,profile,mode,'blockjobs');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const create=mode==='create';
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
await session(async({batch,until,wait,text})=>{
    const start=text().length;
    await batch(['forceload add -380 -380','forceload add 388 388','forceload add -380 388',other+'forceload add 388 388']);
    await until(['execute if loaded '+a+' if loaded '+b+' if loaded '+c+' run say RF_B_READY',
        other+'execute if loaded '+b+' run say RF_B_NETHER'],s=>s.includes('[Server] RF_B_READY')&&s.includes('[Server] RF_B_NETHER'));
    const initial=await batch([status,'regionforge compat']);
    assert.match(initial,/feature=machines blockedBy=\S*regionforgeprobe/);
    assert.match(initial,/machines=false/);
    assert.match(initial,/entityClocks=true/);
    await batch([place,'setblock '+b+' barrel','setblock '+c+' barrel',other+'setblock '+b+' barrel']);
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
if(mode!=='disabled')await session(async({batch,until})=>{
    await until(verify,checked,40000);
    const s=nums(await batch(status));
    assert.equal(s.blockJobs+s.blockJobCommits+s.blockJobErrors,0);
    return {reopened:true,replayed:0,emeralds:create?20:33,drive:create};
});
save();

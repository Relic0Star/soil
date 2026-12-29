// Commands only. A real /forceload ticket is kept as a control across restart.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';

const [dir,profile,...extra]=process.argv.slice(2);
assert(dir&&profile&&!extra.length);
const {session,save,results}=lab(dir,profile,'auto','destinations');
assert.deepEqual(results.mods,['regionforge-1.20.1-0.5.9.jar']);
const prefix='regionforge prepare ', status=prefix+'status', add=prefix+'add ', check=prefix+'check ';
function state(text){
    const line=text.match(/prepare waiting=[^\r\n]+/g)?.at(-1);
    assert.ok(line,text.slice(-500));
    const row=nums(line);
    assert.equal(row.limit,16);
    assert.equal(row.failed+row.releaseErrors+row.timedOut+row.expired,0);
    assert.ok(row.loading<=2);
    assert.ok(row.waiting+row.loading+row.ready+row.draining<=row.limit);
    return row;
}
const total=s=>s.waiting+s.loading+s.ready+s.draining;
const probe=async (batch,target,expected)=>{
    const line=await batch([
        'execute store success score forced verify run forceload query '+target,
        'scoreboard players get forced verify'
    ]);
    assert.ok(line.includes('forced has '+expected+' [verify]'),line.slice(-500));
};
await session(async ({batch,until})=>{
    assert.equal(total(state(await batch(status))),0);
    const mark=async()=>Number((await batch('regionforge health mark')).match(/health cursor=(\d+)/)?.[1]);
    const before=await mark();
    assert(Number.isSafeInteger(before));
    await until('regionforge health mark',s=>nums(s).cursor>before);
    const inside=await mark();
    await until('regionforge health mark',s=>nums(s).cursor>inside);
    for(const start of [before,inside]){
        const stat=nums(await batch('regionforge health since '+start));
        assert.equal(stat.window,stat.cursor-start);
        assert.equal(stat.samples,stat.window);
        assert.equal(stat.workOver50,stat.workOver56);
        assert(stat.intervalMax>=stat.workMax&&stat.workMax>0&&stat.gaps===0);
    }
    assert.match(await batch('regionforge health since 0'),/No complete continuous tick history/);

    await batch(['scoreboard objectives add verify dummy','forceload add 16 16']);
    await probe(batch,'16 16',1);
    const commands=[add+'-385 -383',add+'-400 -384',add+'16 16','execute in minecraft:the_nether run '+add+'16 16'];
    const first=await batch(commands);
    assert.equal((first.match(/prepare QUEUED/g)||[]).length,3);
    assert.match(first,/prepare DUPLICATE dimension=minecraft:overworld chunk=-25,-24/);
    assert.match(first,/prepare QUEUED dimension=minecraft:the_nether chunk=1,1/);
    await until(status,s=>state(s).ready===3);
    const ready=await batch([check+'-385 -383',check+'16 16','execute in minecraft:the_nether run '+check+'16 16',
        'execute if loaded -385 -60 -383 run say RF_DESTINATION_OK']);
    assert.equal((ready.match(/prepare ready=true/g)||[]).length,3);
    assert.match(ready,/\[Server\] RF_DESTINATION_OK/);
    await probe(batch,'-385 -383',0);
    const retiring=await batch([prefix+'clear',check+'-385 -383',prefix+'clear',status]);
    assert.match(retiring,/prepare cleared=3 graceTicks=40/);
    assert.match(retiring,/prepare cleared=0/);
    assert.match(retiring,/prepare ready=false /);
    assert.equal(state(retiring).draining,3);
    const retired=state(await until(status,s=>!total(state(s))));
    assert.equal(retired.released,3);
    await probe(batch,'16 16',1);
    await batch('worldborder set 512');
    assert.match(await batch(add+'320 320'),/inside the world border/);
    await batch('worldborder set 59999968');
    const full=await batch([...Array.from({length:16},(_,i)=>add+(i%4*16)+' '+(Math.floor(i/4)*16)),add+'64 64',status]);
    assert.match(full,/Preparation rejected: FULL/);
    assert.equal(total(state(full)),16);
    await until(status,s=>state(s).ready>=1);
    const off=await batch(['regionforge off',status,add+'100 100']);
    assert.equal(total(state(off)),0);
    assert.match(off,/enabled=false/);
    assert.match(off,/preparation is disabled/);
    await batch(['regionforge auto',add+'-385 -383']);
    await until(status,s=>state(s).ready===1);
    await probe(batch,'16 16',1);
    // Stop with a live, temporary ticket, without manually clearing it.
    return {overlappingWindows:2,dimensions:2,requested:3,negativeCoordinates:true,retired:retired.released,full:16,off:true,stoppingWith:1};
});
await session(async ({batch})=>{
    const fresh=state(await batch(status));
    assert.equal(total(fresh)+fresh.released,0);
    assert.match(await batch(check+'-385 -383'),/prepare ready=false /);
    await probe(batch,'-385 -383',0);
    await probe(batch,'16 16',1);
    await batch('forceload remove 16 16');
    await probe(batch,'16 16',0);
    return {restart:true,transientRestored:0,operatorPreserved:1};
});
save();

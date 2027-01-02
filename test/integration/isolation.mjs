import {lab,nums} from './lab.mjs';
import assert from 'node:assert/strict';

const [root,profile]=process.argv.slice(2);
const {session,save,results}=lab(root,profile,'probe','isolation');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const cells=[[-384,-384],[384,-384],[-384,384],[384,384]];
const all=[...cells,[-320,-384],[-363,-371]];
const loaded=all.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_LOADED_'+i+'_YES');
const marker=['execute if block -382 85 -382 minecraft:diamond_block run say RF_DIAMOND',
    'execute if block -318 85 -382 minecraft:emerald_block run say RF_EMERALD',
    'execute if block 386 85 386 minecraft:gold_block run say RF_GOLD'];
const report=['rfclock report','regionforge status','regionforge regions',...marker];
const read=out=>({...nums(out),proof:out.split(/\r?\n/).find(l=>l.startsWith('RF_CLOCK_RESULT '))});
const ready=s=>s.includes('[Server] RF_GOLD')&&s.includes('remote=24 ')&&s.includes('far=COMMITTED');
const done=s=>s.includes('local=9 ')&&s.includes('remote=24 ')&&['RF_DIAMOND','RF_GOLD','RF_EMERALD'].every(x=>s.includes('[Server] '+x));
await session(async ({batch,until,wait,text,delay})=>{
    await batch(all.map(([x,z])=>'forceload add '+x+' '+z));
    await until(loaded,s=>(s.match(/RF_LOADED_\d+_YES/g)??[]).length===all.length);
    await batch(cells.map(([x,z])=>'fill '+x+' 78 '+z+' '+(x+15)+' 78 '+(z+15)+' minecraft:stone'));
    await batch('fill -365 78 -373 -360 78 -368 minecraft:stone');
    let from=text().length;
    await batch('rfclock arm');
    await wait('RF_CLOCK_HELD',from,5000);
    let held;
    try {
        const summon=[];
        for(const [x,z] of cells)for(let i=0;i<8;i++)for(let j=0;j<2;j++){
            let tag=x<0&&z<0&&i===0&&j===0?',"rf_split"':'';
            summon.push('summon item '+(x+2.5+(i%4)*3)+' 79 '+(z+2.5+Math.floor(i/4)*4)+
                ' {Tags:["rf_clock"'+tag+'],PickupDelay:3000s,Item:{id:"minecraft:apple",Count:1b}}');
        }
        from=text().length;
        const out=await batch(['rfclock jobs',...summon]);
        assert.equal((out.match(/Summoned new /g)??[]).length,64);
        await wait('RF_CLOCK_CAPTURED',from,5000);
        await batch('rfclock shift');
        const before=await until(report,ready,7000);
        held=read(before);
        console.log('held',held.proof);
        assert.equal(held.local,16,'slow cell acted before release');
        assert.equal(held.apples,64);
        assert.equal(held.steps,8);
        assert.ok(held.elapsed>=40 && held.clockPeak>=2 && held.clockConflicts>0 && held.mergePending>=16);
        assert.equal(held.mergedItems,24);
        assert.equal(held.clockParked,1);
        // A lone running blocker cannot trigger an alternating turn.
        for(const key of ['clockYielding','clockYieldWindows','clockYieldExpired'])assert.equal(held[key],0,key);
        assert.equal(held.clockTurns,0);
        // Keep the blocking calculation live through several more ticks.
        // No new arrivals, hence no additional wakeup or conflict.
        await delay(225);
        const flushed=await batch(['save-all flush',...report]);
        assert.match(flushed,/Saved the game/);
        const still=read(flushed);
        assert.equal(still.saveFlushCount,held.saveFlushCount+1);
        assert.equal(still.saveTimingDropped,0);
        assert.match(still.proof,/held=true wrongOwner=false/);
        assert.doesNotMatch(still.proof,/adjacent=|slow=|moved=/);
        assert.doesNotMatch(flushed,/\[Server\] RF_(DIAMOND|EMERALD)/);
        assert.deepEqual([still.apples,still.local,still.remote,still.steps],[64,16,24,8]);
        held.flushWhileBlocked={count:still.saveFlushCount,lastUs:still.saveFlushLastUs,proof:still.proof};
        assert.equal(still.clockParked,1);
        assert.equal(still.clockConflicts,held.clockConflicts);
        assert.equal(still.clockHandoffs,held.clockHandoffs);
        held.stableTicks=still.elapsed-held.elapsed;
        assert.ok(held.stableTicks>=2);
        assert.match(held.proof,/held=true wrongOwner=false/);
        assert.match(held.proof,/cancel=CANCELLED/);
        assert.match(held.proof,/unloaded=UNLOADED/);
        assert.match(held.proof,/error=FAILED/);
        assert.doesNotMatch(held.proof,/adjacent=|slow=|moved=/);
        assert.doesNotMatch(before,/\[Server\] RF_(DIAMOND|EMERALD)/);
        // Moving one source after capture must invalidate the old AABB pair.
        assert.match(await batch('rfclock split'),/RF_CLOCK_SPLIT/);
    } finally { await batch('rfclock release'); }
    const after=read(await until(report,done,6000));
    console.log('released',after.proof);
    assert.equal(after.apples,64);
    assert.equal(after.mergedItems,31);
    assert.ok(after.mergeMoved>=1,'source crossing a chunk should invalidate the old search');
    assert.equal(after.clockErrors,3);
    assert.equal(after.modErrors,3);
    assert.equal(after.modPending,0);
    assert.equal(after.modCommitted,1);
    for(const key of ['clockCapture','clockCommit','mailCapture','mailCompute','mailCommit'])
        assert.ok(after.proof.includes(key+'=ISOLATED'),key);
    assert.match(after.proof,/mailNext=COMMITTED/);
    assert.equal(after.clockPending,0);
    assert.equal(after.clockParked,0);
    assert.equal(after.clockTurns,0);
    // Releasing the blocked cell can cause its overdue follow-up to
    // queue behind the neighbour's reserved turn. Count both directions.
    assert.ok(after.clockHandoffs>held.clockHandoffs);
    assert.equal(after.clockHandoffs-held.clockHandoffs,
        held.clockParked+after.clockConflicts-held.clockConflicts);
    assert.equal(after.mergePending,0);
    assert.match(after.proof,/moved=STALE/);
    assert.match(after.proof,/adjacent=COMMITTED/);
    assert.match(after.proof,/slow=COMMITTED/);
    assert.match(after.proof,/held=false wrongOwner=false/);
    // No late commit into the next epoch, even if off and auto are toggled while a worker is live.
    from=text().length;
    await batch(['setblock -382 85 -382 air','rfclock arm']);
    await wait('RF_CLOCK_HELD',from,5000);
    let stopped;
    try { stopped=read(await batch(['regionforge off',...report])); }
    finally { await batch(['regionforge auto','rfclock release']); }
    assert.equal(stopped.clockParked+stopped.clockTurns,0);
    assert.equal(stopped.clockYielding,0);
    assert.match(stopped.proof,/slow=STOPPED/);
    await delay(500);
    const resumed=await batch(report);
    assert.doesNotMatch(resumed,/\[Server\] RF_DIAMOND/);
    assert.equal(nums(resumed).clockPending,0);
    await batch('setblock -382 85 -382 diamond_block');
    return {held,after,stopped};
});
await session(async ({until})=>{
    await until(loaded,s=>(s.match(/RF_LOADED_\d+_YES/g)??[]).length===all.length);
    const persisted=read(await until(report,done));
    assert.equal(persisted.apples,64);
    assert.equal(persisted.local,9);
    assert.equal(persisted.remote,24);
    return {persisted};
});
save();

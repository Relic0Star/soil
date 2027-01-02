// Independent clock isolation with observable vanilla furnace state.
import {lab,nums} from './lab.mjs';
import assert from 'node:assert/strict';
const [root,profile]=process.argv.slice(2);
const {session,save,results}=lab(root,profile,'probe','furnaces');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const ovens={slow:'-382 80 -382',near:'-318 80 -382',fast:'386 80 386',empty:'387 80 386',swap:'388 80 386',blast:'389 80 386',smoke:'390 80 386'};
const names=Object.keys(ovens);
const stalled=['slow','near'];
const trio=[...stalled,'fast'];
const cells=['-6,-6','-5,-6','6,6'];
const ready=['execute if loaded '+ovens.slow+' if loaded '+ovens.near+' if loaded '+ovens.smoke+' run say RF_OVENS_LOADED'];
const inspect=which=>[...which.map(name=>'data get block '+ovens[name]),'regionforge status','rfclock report'];
const query=inspect(names);
function place(name){
    const type=name==='blast'?'blast_furnace':name==='smoke'?'smoker':'furnace';
    const item=name==='smoke'?'porkchop':'iron_ore';
    return 'setblock '+ovens[name]+' minecraft:'+type+'{CookTimeTotal:'+(type==='furnace'?200:100)+
        ',Items:[{Slot:0b,id:"minecraft:'+item+'",Count:1b},{Slot:1b,id:"minecraft:coal",Count:1b}]}';
}
function parse(s,which=names){
    const answer={stats:nums(s)};
    for(const name of which) {
        const pos=ovens[name];
        const prefix=pos.split(' ').join(', ')+' has the following block data: ';
        const line=s.split(/\r?\n/).find(l=>l.includes(prefix));
        assert.ok(line,'No data for '+name);
        const progress=Number(line.match(/CookTime: (\d+)/)?.[1]);
        const lit=Number(line.match(/BurnTime: (\d+)/)?.[1]);
        const ids=[...line.matchAll(/Slot: (\d)b, id: "minecraft:([^"]+)", Count: (\d+)b/g)].map(m=>[+m[1],m[2],+m[3]]);
        assert.ok(Number.isFinite(progress)&&Number.isFinite(lit));
        answer[name]={progress,lit,ids};
    }
    return answer;
}
function sample(out){
    const state=parse(out,trio);
    state.proof=out.split(/\r?\n/).find(line=>line.startsWith('RF_CLOCK_RESULT '));
    assert.match(state.proof,/\bheld=true wrongOwner=false\b/);
    for(const name of trio){
        assert.deepEqual(state[name].ids,[[0,'iron_ore',1]]);
        assert.equal(state[name].progress+state[name].lit,1601,name);
    }
    assert.equal(state.stats.clockErrors,0);
    assert.equal(state.stats.cookRejected,0);
    assert.equal(state.stats.clockParked,1);
    return state;
}
function timing(out,cell){
    const lines=out.split(/\r?\n/).filter(l=>l.includes('minecraft:overworld cell=['+cell+'] '));
    assert.equal(lines.length,1,'missing or duplicate cell '+cell);
    const line=lines[0];
    assert.match(line,/cellWarmup=false cellActive=true/);
    assert.match(line,/\bcellDraining=false\b/);
    const flags=line.match(/\bbusy=(true|false)\b.*\bcellParked=(true|false)\b/);
    assert.ok(flags,line);
    const {ticks,cellTPS,cellMSPT,cellSamples,cellWindowMS,cellBusyMS,cellWaitMS}=nums(line);
    assert.equal(cellWindowMS,1000);
    assert.ok(cellBusyMS>=0);
    return {ticks,busy:flags[1]==='true',cellParked:flags[2]==='true',cellTPS,cellMSPT,cellSamples,cellWindowMS,cellBusyMS,cellWaitMS};
}
const normal=state=>{
    for(const name of [...trio,'swap'])assert.ok(state[name].lit>0);
    for(const name of [...trio,'blast','smoke'])if(!state[name].ids.some(([i])=>i===2))
        assert.equal(state[name].progress+state[name].lit,(name==='blast'||name==='smoke'?800:1600)+1,name);
    assert.equal(state.stats.clockErrors,0);
    assert.equal(state.stats.cookRejected,0);
};
const completed=[...trio,'swap','blast','smoke'];
const done=out=>completed.every(name=>parse(out)[name].ids.some(([i])=>i===2));
function checkFinal(state) {
    for(const name of completed){
        const result=name==='smoke'?'cooked_porkchop':name==='swap'?'gold_ingot':'iron_ingot';
        assert.deepEqual(state[name].ids,[[2,result,1]],name);
        assert.equal(state[name].progress,0);
    }
    assert.deepEqual(state.empty.ids,[]);
    assert.equal(state.empty.progress,0);
}
await session(async ({batch,until,wait,text,delay})=>{
    await batch(['forceload add -384 -384','forceload add -320 -384','forceload add 384 384']);
    await until(ready,s=>s.includes('RF_OVENS_LOADED'));
    const from=text().length;
    await batch('rfclock arm');
    await wait('RF_CLOCK_HELD',from,5000);
    let held,isolation;
    try {
        await batch(trio.map(place));
        const observe=inspect(trio);
        const before=sample(await until(observe,out=>parse(out,trio).fast.progress>=15));
        assert.equal(before.stats.cellChunks,4);
        assert.ok(before.stats.workers>=2);
        for(const name of stalled)assert.equal(before[name].progress,1,name);
        // Exclude the first and last command round trips from the measured lower bound.
        const start=performance.now();
        await delay(325);
        const middle=sample(await batch(observe));
        await delay(325);
        const elapsedMs=Math.floor(performance.now()-start);
        const clocks=await until([...observe,'regionforge regions'],out=>
            cells.every(cell=>out.split(/\r?\n/).some(l=>l.includes('minecraft:overworld cell=['+cell+'] ') && l.includes('cellWarmup=false'))),3000);
        const after=sample(clocks);
        assert.ok(elapsedMs>=500);
        for(const [prev,next] of [[before,middle],[middle,after]]){
            for(const name of stalled)assert.deepEqual(next[name],prev[name],name+' furnace advanced');
            assert.ok(next.fast.progress>prev.fast.progress,'far furnace did not advance');
            assert.ok(next.stats.elapsed>prev.stats.elapsed,'game clock did not advance');
            assert.ok(next.stats.cookSteps>prev.stats.cookSteps,'no regional cooking steps');
            if('cookWaits' in prev.stats || 'cookWaits' in next.stats)
                assert.ok(next.stats.cookWaits>prev.stats.cookWaits,'no regional cooking waits');
        }
        assert.match(clocks,/cadence=independent-simulation/);
        const [blocked,parked,advancing]=cells.map(cell=>timing(clocks,cell));
        for(const idle of [blocked,parked])assert.deepEqual([idle.ticks,idle.cellTPS,idle.cellMSPT,idle.cellSamples],[0,0,-1,0]);
        assert.deepEqual([blocked.busy,blocked.cellParked,blocked.cellWaitMS],[true,false,0]);
        assert.deepEqual([parked.busy,parked.cellParked,parked.cellBusyMS],[false,true,0]);
        assert.ok(parked.cellWaitMS>=500);
        assert.deepEqual([advancing.cellParked,advancing.cellWaitMS],[false,0]);
        assert.ok(blocked.cellBusyMS>=500 && advancing.cellSamples>0 && advancing.cellMSPT>=0);
        assert.ok(advancing.ticks>=advancing.cellSamples);
        assert.equal(advancing.cellTPS,Math.min(20,advancing.cellSamples));
        isolation={elapsedMs,before,middle,after,blocked,parked,advancing};
        await batch(names.filter(name=>!trio.includes(name)).map(place));
        const initial=parse(await until(query,out=>{
            const state=parse(out);
            return state.fast.progress>=15&&state.empty.progress>=15&&state.swap.progress>=15;
        }));
        for(const name of stalled)assert.deepEqual(initial[name],after[name],name+' furnace advanced');
        assert.ok(initial.slow.progress>0&&initial.slow.progress<5,'No isolated clock');
        await batch(['data remove block '+ovens.empty+' Items[{Slot:0b}]',
            'data merge block '+ovens.swap+' {CookTime:0,Items:[{Slot:0b,id:"minecraft:gold_ore",Count:1b}]}']);
        await delay(1300);
        held=parse(await batch(query));
        console.log('blocked',held.slow.progress,'parked',held.near.progress,'far',held.fast.progress,'elapsed',held.stats.elapsed);
        normal(held);
        assert.equal(held.stats.clockParked,1);
        for(const name of stalled)assert.deepEqual(held[name],initial[name],name+' furnace advanced');
        assert.ok(held.fast.progress>=initial.fast.progress+16&&held.stats.cookSteps>=50);
        assert.equal(held.empty.progress,0);
        assert.deepEqual(held.empty.ids,[]);
        assert.deepEqual(held.swap.ids,[[0,'gold_ore',1]]);
        assert.ok(held.swap.progress>0&&held.swap.progress<held.fast.progress);
        assert.ok(held.stats.cookInvalidations>=2);
    } finally { await batch('rfclock release'); }
    const resumed=parse(await until(query,out=>{
        const state=parse(out);
        return stalled.every(name=>state[name].progress>=15);
    }));
    normal(resumed);
    assert.ok(resumed.stats.clockHandoffs>held.stats.clockHandoffs,'neighbour was not woken after release');
    assert.ok(resumed.slow.progress<resumed.fast.progress);
    const start=text().length;
    await batch('reload');
    await wait(' advancements',start,35000);
    await delay(600);
    const saved=parse(await batch(query));
    normal(saved);
    for(const name of stalled)assert.ok(saved[name].progress>resumed[name].progress,name);
    assert.ok(saved.stats.cookInvalidations>held.stats.cookInvalidations,'recipe reload did not invalidate old state');
    assert.ok(saved.slow.progress<200);
    return {held,resumed,saved,isolation};
});
await session(async ({until,batch})=>{
    await until(ready,s=>s.includes('RF_OVENS_LOADED'));
    const loaded=parse(await batch(query));
    for(const name of stalled)assert.ok(loaded[name].progress>=results.runs[0].saved[name].progress,'lost '+name+' cook progress during restart');
    const finished=parse(await until(query,done,25000));
    checkFinal(finished);
    assert.ok(finished.stats.cookSteps>100);
    console.log('smelted',completed.length,'recipes, empty furnace produced nothing');
    return {loaded,finished};
});
await session(async ({until,batch})=>{
    await until(ready,s=>s.includes('RF_OVENS_LOADED'));
    const final=parse(await batch(query));
    checkFinal(final);
    return {final};
});
save();

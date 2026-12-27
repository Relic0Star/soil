// Independent clock isolation with observable vanilla furnace state.
import {lab,nums} from './lab.mjs';
import assert from 'node:assert/strict';
const [root,profile]=process.argv.slice(2);
const {session,save,results}=lab(root,profile,'probe','furnaces');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const ovens={slow:'-382 80 -382',fast:'386 80 386',empty:'387 80 386',swap:'388 80 386',blast:'389 80 386',smoke:'390 80 386'};
const names=Object.keys(ovens);
const ready=['execute if loaded '+ovens.slow+' if loaded '+ovens.smoke+' run say RF_OVENS_LOADED'];
const query=[...Object.values(ovens).map(pos=>'data get block '+pos),'regionforge status','rfclock report'];
function parse(s){
    const answer={stats:nums(s)};
    for(const [name,pos] of Object.entries(ovens)) {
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
const normal=state=>{
    for(const name of ['slow','fast','swap'])assert.ok(state[name].lit>0);
    for(const name of ['slow','fast','blast','smoke'])if(!state[name].ids.some(([i])=>i===2))
        assert.equal(state[name].progress+state[name].lit,(name==='blast'||name==='smoke'?800:1600)+1,name);
    assert.equal(state.stats.clockErrors,0);
    assert.equal(state.stats.cookRejected,0);
};
const completed=['slow','fast','swap','blast','smoke'];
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
    await batch(['forceload add -384 -384','forceload add 384 384']);
    await until(ready,s=>s.includes('RF_OVENS_LOADED'));
    const from=text().length;
    await batch('rfclock arm');
    await wait('RF_CLOCK_HELD',from,5000);
    let held;
    try {
        await batch(names.map(name=>{
            const type=name==='blast'?'blast_furnace':name==='smoke'?'smoker':'furnace';
            const item=name==='smoke'?'porkchop':'iron_ore';
            return 'setblock '+ovens[name]+' minecraft:'+type+'{CookTimeTotal:'+(type==='furnace'?200:100)+
                ',Items:[{Slot:0b,id:"minecraft:'+item+'",Count:1b},{Slot:1b,id:"minecraft:coal",Count:1b}]}';
        }));
        const initial=parse(await until(query,out=>parse(out).fast.progress>=15));
        assert.ok(initial.slow.progress>0&&initial.slow.progress<5,'No isolated clock');
        await batch(['data remove block '+ovens.empty+' Items[{Slot:0b}]',
            'data merge block '+ovens.swap+' {CookTime:0,Items:[{Slot:0b,id:"minecraft:gold_ore",Count:1b}]}']);
        await delay(1300);
        held=parse(await batch(query));
        console.log('blocked',held.slow.progress,'far',held.fast.progress,'elapsed',held.stats.elapsed);
        normal(held);
        assert.deepEqual(held.slow,initial.slow,'stalled region advanced');
        assert.ok(held.fast.progress>=initial.fast.progress+16&&held.stats.cookSteps>=50);
        assert.equal(held.empty.progress,0);
        assert.deepEqual(held.empty.ids,[]);
        assert.deepEqual(held.swap.ids,[[0,'gold_ore',1]]);
        assert.ok(held.swap.progress>0&&held.swap.progress<held.fast.progress);
        assert.ok(held.stats.cookInvalidations>=2);
    } finally { await batch('rfclock release'); }
    const resumed=parse(await until(query,out=>parse(out).slow.progress>=15));
    normal(resumed);
    assert.ok(resumed.slow.progress<resumed.fast.progress);
    const start=text().length;
    await batch('reload');
    await wait(' advancements',start,35000);
    await delay(600);
    const saved=parse(await batch(query));
    normal(saved);
    assert.ok(saved.slow.progress>resumed.slow.progress);
    assert.ok(saved.stats.cookInvalidations>held.stats.cookInvalidations,'recipe reload did not invalidate old state');
    assert.ok(saved.slow.progress<200);
    return {held,resumed,saved};
});
await session(async ({until,batch})=>{
    await until(ready,s=>s.includes('RF_OVENS_LOADED'));
    const loaded=parse(await batch(query));
    assert.ok(loaded.slow.progress>=results.runs[0].saved.slow.progress,'lost cook progress during restart');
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

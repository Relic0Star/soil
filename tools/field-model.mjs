// Public, offline reproduction. Only allow the measured combinations and
// named build hashes. Different binaries must never be treated as repeats.
import assert from 'node:assert/strict';
import {columns,validate} from '../test/integration/travel-proof.mjs';

export const builds={
    base:'07d364073f014d2126a6568410aab016e6c8492194a874ba341a0fe73d1bf089',
    a:'f21986c61eadb310b53021a0b1a0523a25e4cf05db04dd04201de0c15bdd5c61',
    d:'83bba0798fe3afdf664f53115db0d77cf3ed6cc22ea005ce4e729bf5a46dc085',
    e:'7c7f58698d199beca4a464ff3dcc4ec900140c0d7b3400aae2b61008b4f6669a',
    f:'c7bfcd491742fe43859368b24e2ff7cd01a4c2be935915f6743513db5706b30a',
    g:'a1479fb985fa3bb4e1ecba08beab580a8b02783e523e664d38cb1e7c3ac9db29',
    h:'89286ad5eae181b61e7ee1b39439ea7643c2aa683be27a47b9043692e6d867db',
    i:'a0d19402d3aebfd6e7497a4f238ec555ffdae8bc22f4d76a31d0b3ba92cb8e83',
    j:'0f88a9e0af5f36e8e13f6a8cd9b6f19ba4919c2d4298a5b4f72c83ce2a11d921'
};
const groups=[
    ['base','cold60-base-one','cold60-base-two','cold60-base-three'],
    ['a','cold60-pack-one','cold60-pack-two','cold60-pack-three'],
    ['d','cold60-nohold-a','cold60-nohold-b','cold60-nohold-c','cold60-final-one','cold60-final-two','cold60-final-three','cold60-normal-a','prep60-final-now','prep8-world-4-one','prep40-world-4-a','prep60-world-4-off-a','prep60-world-4-b'],
    ['e','prep8-world-4-sync','prep60-world-4-serial-a','prep60-world-4-io-a','prep60-world-4-io-b','prep60-world-6-io-a','prep60-world-4-io-long','prep60-world-6-io-long'],
    ['f','prep60-world-6-index-a'],
    ['g','prep60-world-6-idx-g'],
    ['h','prep60-world-6-pace-h'],
    ['i','prep60-world-6-edits-i'],
    ['j','prep60-world-6-mid-j','prep60-world-4-mid-r','prep60-world-6-mid-r']
];
export const profiles=groups.flatMap(([build,...labels])=>labels.map(label=>({build,label})));
export const context={version:'0.5.9',minecraft:'1.20.1',forge:'47.4.32',java:17,cpu:'Xeon E5-2666 v3',
    logicalProcessors:20,workers:8,maxHeapGiB:4,spacing:320,plugins:0,otherMods:0,
    normalSeed:84570031,syncChunkWrites:true,columns,profiles};
export const tps=t=>Math.min(20,t.summary.ticks*1000/t.summary.durationMs);
export const atSave=(t,n)=>t.intervals.find(([end,count])=>end>=n&&n>end-count);
// Count reported TPS windows. A window containing a checkpoint can also
// include unrelated work, so compare it with the rest without assigning cause.
export function stability(trial) {
    const checkpoints=new Set([atSave(trial,6000),atSave(trial,12000)]);
    assert.equal(checkpoints.size,2);
    assert.ok(!checkpoints.has(undefined));
    let slow=0,otherSlow=0,verySlow=0,overBudget=0,otherMax=0,consecutive=0,longest=0;
    for(const row of trial.intervals){
        const checkpoint=checkpoints.has(row);
        if(!checkpoint)otherMax=Math.max(otherMax,row[7]);
        if(row[4]>50)overBudget++;
        if(row[2]<18)verySlow++;
        if(row[2]<19){
            slow++;
            if(!checkpoint)otherSlow++;
            longest=Math.max(longest,++consecutive);
        }else consecutive=0;
    }
    return {slow,otherSlow,verySlow,overBudget,longest,otherMax};
}
export function verifyProfile(t,{label,build}){
    validate(t);
    assert.equal(t.core,builds[build],label+' core');
    const [,route,count]=label.match(/^(cold|prep)(8|40|60)-/);
    const view=label.match(/-world-([46])-/)?.[1];
    const off=label.includes('-off-');
    const longTrial='fghij'.includes(build)||label.endsWith('-long');
    const windows=longTrial?120:count==='8'?4:label==='prep60-world-6-io-a'?12:8;
    assert.deepEqual([t.layout,t.coverage,t.players,t.route,t.mode,t.windows],
        ['soak','continuous',Number(count),route==='cold'?'cold':'prepare',off?'off':'auto',windows],label);
    const controls=!['base','a'].includes(build);
    assert.equal(!!t.experiment,controls);
    if(controls){
        const e=t.experiment;
        assert.deepEqual([e.terrain,e.view,e.holds,e.uniformWrites],
            [view?'normal':'flat',Number(view??4),!off&&!label.includes('-nohold-'),!off&&!label.includes('-normal-')],label);
    }
    const {storage:s}=t;
    assert.equal(!!s,'efghij'.includes(build));
    if(s){
        assert.equal(s.parallel,!label.includes('-serial-'));
        assert.equal(!!s.lookup,'fghij'.includes(build));
        assert.equal(!!s.paced,'hij'.includes(build));
        assert.equal(s.tickIndex?.indexBlocks!==undefined,'ghij'.includes(build));
        assert.equal(s.tickIndex?.indexEdits!==undefined,'ij'.includes(build));
        assert.equal(s.autosave?.middleWrites!==undefined,build==='j');
    }
    if(windows===120){
        assert.ok(atSave(t,6000)&&atSave(t,12000));
        assert.ok(t.firstTick<6000&&t.intervals.at(-1)[0]>12000);
    }
    return t;
}
export function verifyField(result){
    const {trials,...settings}=result;
    assert.deepEqual(settings,context);
    assert.equal(trials.length,profiles.length);
    assert.equal(new Set(trials.map(t=>t.receipt)).size,profiles.length);
    assert.equal(new Set(profiles.map(p=>p.label)).size,profiles.length);
    for(const [i,t] of trials.entries())verifyProfile(t,profiles[i]);
    // A single clean pass is valid, but at least one build J run must
    // exercise real middle and late writes on the larger view distance.
    assert.ok(trials.some(t=>t.core===builds.j&&t.experiment.view===6&&
        t.storage.autosave.middleWrites>0&&t.storage.autosave.lateWrites>0));
    return result;
}

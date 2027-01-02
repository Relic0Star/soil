import assert from 'node:assert/strict';
import test from 'node:test';
import {strictArguments,readStrictGates,checkStrictSample} from './crowd-guards.mjs';

const ids=['clumps','ferritecore','mixinextras','modernfix'];
const features=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires'];
const report=()=>[
    {type:'compat',schema:1,mode:'auto',profile:'strict',dimension:'minecraft:overworld',entries:4,
        page:1,pages:1,nextPage:0,liveGuard:'unreviewed-mods',dimensionGuard:'unreviewed-mods',
        vanillaEligibleAtStartup:false,conflicts:0},
    ...features.map(feature=>({type:'compat_feature',feature,reviewClear:false,state:'blocked',blockedCount:4,
        blockedBy:ids.slice(),reasons:['mod-review']})),
    ...ids.map(id=>({type:'compat_mod',id,legacyTrusted:false,reviewed:[],blocked:features.slice()}))
];
const lines=rows=>rows.map(r=>'[Server thread/INFO] '+JSON.stringify(r)).join('\n');

test('strict three-mod trials have a dedicated label and fixed workload',()=>{
    assert.deepEqual(strictArguments(['lab','forge40-4-a','normal4']),
        ['lab','forge40-4-a','auto','prepare','40','60','soak','normal4']);
    assert.equal(strictArguments(['lab','forge40-6-b','normal6']).at(-1),'normal6');
    for(const args of [['lab','forge40-6-a','normal4'],['lab','prep40-world-4-a','normal4'],
        ['lab','forge40-4-a','flat'],['lab','forge40-4-a','normal4','off'],['lab','../test','normal4']])
        assert.throws(()=>strictArguments(args),assert.AssertionError);
});

test('strict trial requires the complete eight-feature report and exact embedded mod IDs',()=>{
    assert.equal(readStrictGates(lines(report())).features.length,8);
    for(const change of [
        r=>r[0].profile='utility',r=>r[0].mode='off',r=>r[0].liveGuard='open',r=>r[0].vanillaEligibleAtStartup=true,
        r=>r[0].entries=5,r=>r[0].pages=2,r=>r.splice(5,1),r=>r[4].state='eligible',r=>r[5].blockedBy.pop(),
        r=>r[6].reasons=[],r=>r[8].reviewClear=true,r=>r[9].legacyTrusted=true,r=>r[10].reviewed.push('hoppers'),
        r=>r[11].id='other',r=>r[12].blocked.pop(),r=>r.push(r[0])
    ]){
        const result=report();
        change(result);
        assert.throws(()=>readStrictGates(lines(result)),assert.AssertionError);
    }
});

test('a strict sample cannot silently lose a counter or enter a protected path',()=>{
    const row={workers:4,worldBatches:0,entityBatches:0,entityPeak:0,callbackBatches:0,randomBatches:0,
        hopperBatches:0,hopperPeak:0,hopperTransfers:0,hopperTicks:0,hopperOwnerCalls:0,hopperBuffered:0,
        machineBatches:0,machineTicks:0,joinedMachineTicks:0,cookWindows:0,campfireSteps:0,errors:0};
    // Record the very same keys we check, including joinedMachineTicks, which
    // the original core-only sampler does not copy into its receipt.
    assert.deepEqual(checkStrictSample({...row,regionPeak:3}),row);
    for(const key of Object.keys(row)){
        assert.throws(()=>checkStrictSample({...row,[key]:1}),assert.AssertionError);
        const incomplete={...row};delete incomplete[key];
        assert.throws(()=>checkStrictSample(incomplete),assert.AssertionError);
    }
});

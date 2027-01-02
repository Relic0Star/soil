// Unit tests for the activity protocol only. Synthetic rows never enter integration evidence.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {readFrozen} from './compat-activity.mjs';

function frames() {
    const keys=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires'];
    const routes=['DIMENSION','REGION','OWNER','UNEXPECTED','REGION','OWNER','CLOCK_APPLIED','CLOCK_APPLIED'];
    const counters=['dimension','region','owner','unexpected','region','owner','clockApplied','clockApplied'];
    const header={type:'compat_activity',schema:1,scope:'server',maxEntries:256,gateDimension:'minecraft:overworld',
        recording:false,startedMs:321,elapsedMs:18,
        dropped:0,entries:9,page:1,pages:2,nextPage:2};
    const features=keys.map((feature,i)=>({type:'compat_activity_feature',feature,eligibleNow:true,
        owner:0,region:0,clockApplied:0,dimension:0,handoff:0,unexpected:0,failures:0,handoffNanos:0,[counters[i]]:i+1}));
    Object.assign(features[1],{handoff:3,failures:1,handoffNanos:123});
    const rows=keys.map((feature,i)=>({type:'compat_operation',feature,operation:'test',route:routes[i],
        reason:'test',subject:'',count:i+1,failures:0,nanos:0}));
    const last={type:'compat_operation',feature:'entities',operation:'EQUIPMENT',route:'HANDOFF',
        reason:'EXTENDED_MOD_SET',subject:'',count:3,failures:1,nanos:123};
    return [[header,...features,...rows],[{...header,page:2,nextPage:0},last]];
}
const play=pages=>readFrozen(async command=>{
    const n=Number(command.match(/json (\d+)$/)?.[1]);
    assert.ok(pages[n-1]&&n<=2,'unexpected page');
    return pages[n-1].map(row=>'[Server thread/INFO] '+JSON.stringify(row)).join('\n');
});

test('all six routes contribute to the corresponding totals across pages',async()=>{
    const frozen=await play(frames());
    assert.equal(frozen.operations.length,9);
    assert.equal(frozen.features.length,8);
    assert.equal(frozen.features[3].unexpected,4);
    const empty=frames()[0].slice(0,9);
    Object.assign(empty[0],{entries:0,pages:1,nextPage:0,startedMs:0,elapsedMs:0});
    for(const row of empty.slice(1))for(const key of ['region','dimension','clockApplied','owner','handoff','unexpected','failures','handoffNanos'])row[key]=0;
    assert.equal((await play([empty])).operations.length,0);
});

test('reject gaps, loops, duplicates, changed metadata and inconsistent route accounting',async()=>{
    for(const damage of [
        p=>p[0][0].nextPage=1,
        p=>p.forEach(page=>page[0].scope='local'),
        p=>p.forEach(page=>page[0].maxEntries=1024),
        p=>p.forEach(page=>page[0].gateDimension='minecraft:the_nether'),
        p=>p[1][0].page=1,
        p=>p[1][0].elapsedMs++,
        p=>p[1][0].startedMs++,
        p=>p[1][0].dropped++,
        p=>p[1][0].recording=true,
        p=>p[0].pop(),
        p=>p[1].pop(),
        p=>p[0].splice(2,1),
        p=>p[1].push(p[0][2]),
        p=>p[0][2].handoff++,
        p=>p[0][2].failures=0,
        p=>p[0][2].handoffNanos++,
        p=>p[0][1].eligibleNow=0,
        p=>p[0][3].owner--,
        p=>p[0][4].unexpected--,
        p=>p[0][7].clockApplied++,
        p=>p[1][1].route='UNKNOWN',
        p=>p[1][1].feature='unknown',
        p=>p[1][1].failures=4,
        p=>p[1][1].count=-1,
        p=>p[1][1].nanos=-1,
        p=>p[1][1].subject=null,
        p=>{p[1][1]={...p[0][10]};p[0][2].region*=2;Object.assign(p[0][2],{handoff:0,failures:0,handoffNanos:0})}
    ]) {
        const pages=frames();
        damage(pages);
        await assert.rejects(play(pages),String(damage));
    }
});

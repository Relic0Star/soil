// Model delayed server-side removal after all client sockets have closed.
import assert from 'node:assert/strict';
import {waitForEmpty} from './disconnect.mjs';

async function simulate(reports,{lag=0,online=60}={}) {
    let time=30;
    const read=async()=>{
        time+=lag;
        const count=reports.length>1?reports.shift():reports[0];
        if(typeof count==='string')return count;
        return 'There are '+count+' of a max of '+online+' players online:';
    };
    return waitForEmpty(read,60,{now:()=>time,wait:async ms=>{time+=ms}});
}
assert.deepEqual(await simulate([0]),{elapsedMs:1700,polls:1,remaining:0});
assert.deepEqual(await simulate([18,18,2,0]),{elapsedMs:2450,polls:4,remaining:18});
assert.deepEqual(await simulate([1,0],{lag:1200}),{elapsedMs:4350,polls:2,remaining:1});
for(const trial of [
    [[1]],[[2,3,0]],[[61,0]],[[0],{online:55}],[[0],{lag:46000}],
    [['no report']],[['There are 0 of a max of 60 and There are 2 of a max of 60']],
    [['There are 0 of a max of 60wrong']],[['There are -1 of a max of 60']]
])await assert.rejects(simulate(...trial));
await assert.rejects(waitForEmpty(async()=>'',0));
console.log('PASS immediate and delayed disconnects, 10 rejected drain checks');

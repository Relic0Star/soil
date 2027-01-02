import assert from 'node:assert/strict';
import {stepWindow,checkStepWindow} from './step-proof.mjs';

const before={animalTicks:36,ownerCalls:72,itemTicks:0,orbTicks:0,fallingTicks:0};
const end={...before,animalTicks:52,ownerCalls:389};
const live=stepWindow(before,end);
assert.deepEqual(live,{animalTicks:16,handoffs:317});
assert.equal(checkStepWindow(live,true,true),285);
assert.equal(checkStepWindow({animalTicks:16,handoffs:316},true,true),284);
assert.equal(checkStepWindow({animalTicks:32,handoffs:364},true,true),300);
assert.equal(checkStepWindow({animalTicks:16,handoffs:32},true,false),0);
assert.equal(checkStepWindow({animalTicks:32,handoffs:65},true,false),1);
for(const events of [false,true])assert.equal(checkStepWindow(stepWindow(before,before),false,events),0);
let rejected=0;
const fail=job=>{assert.throws(job,assert.AssertionError);rejected++};
for(const ticks of [undefined,NaN,Infinity,-16,0,1,15,17,16.5,Number.MAX_SAFE_INTEGER])
    fail(()=>checkStepWindow({...live,animalTicks:ticks},true,true));
for(const n of [0,284,300,315,333,508,316.1,NaN,Infinity,undefined])
    fail(()=>checkStepWindow({...live,handoffs:n},true,true));
for(const n of [0,16,31,49,316])fail(()=>checkStepWindow({animalTicks:16,handoffs:n},true,false));
for(const events of [false,true]){
    fail(()=>checkStepWindow({animalTicks:0,handoffs:1},false,events));
    fail(()=>checkStepWindow({animalTicks:16,handoffs:0},false,events));
}
for(const key of ['orbTicks','fallingTicks','itemTicks']){
    fail(()=>stepWindow(before,{...end,[key]:1}));
    fail(()=>stepWindow(before,{...end,[key]:undefined}));
}
for(const key of Object.keys(before)){
    fail(()=>stepWindow({...before,[key]:-1},end));
    fail(()=>stepWindow(before,{...end,[key]:NaN}));
}
fail(()=>stepWindow(end,before));
console.log('PASS step handoff accounting, idle and active windows,',rejected,'invalid cases rejected');

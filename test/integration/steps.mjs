import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
import {stepWindow,checkStepWindow} from './step-proof.mjs';
const [dir,profile,mode='probe',feature]=process.argv.slice(2);
assert.ok(feature===undefined||feature==='--immediate');
const batched=feature!=='--immediate';
assert.ok(['probe','guard'].includes(mode));
const {session,save}=lab(dir,profile,mode,'steps');
const centers=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
const ready=centers.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_STEPS_'+i+'_READY');
await session(async({batch,until})=>{
    await batch(centers.map(([x,z])=>'forceload add '+x+' '+z));
    await until(ready,s=>(s.match(/RF_STEPS_\d_READY/g)||[]).length===4);
    for(const [x,z] of centers){
        await batch(['fill '+[x,78,z,x+15,78,z+15].join(' ')+' stone',
            ...[2,5,8,11].map(d=>'summon cow '+[x+d+.5,79,z+4.5].join(' ')+
            ' {NoAI:1b,Silent:'+(d===11?'1b':'0b')+',Tags:["rf_steps"],PersistenceRequired:1b}')]);
    }
    // No rfsteps round is active here. Check the two Forge callbacks on
    // stationary cows before attributing any handoffs to the step probe.
    const quiet=nums(await batch(['regionforge auto','regionforge status']));
    const idle=stepWindow(quiet,nums(await until(['regionforge status'],
        s=>mode==='guard'||nums(s).animalTicks-quiet.animalTicks>=16)));
    checkStepWindow(idle,mode==='probe',false);
    console.log('idle owner calls',idle.handoffs,'animal ticks',idle.animalTicks);
    const cases=[];
    for(const [policy,action] of [['auto','start'],['auto','cancel'],['safe','start'],['off','start'],['auto','start']]){
        const before=nums(await batch(['regionforge '+policy,'regionforge status','rfsteps '+action]));
        const end=await until(['rfsteps report','regionforge status'],s=>s.includes('RF_STEP_RESULT completed=16 '));
        const state=nums(end);
        assert.ok(end.includes('ownerBatching='+batched+' '));
        const rounds=state.ownerRounds-before.ownerRounds;
        const peak=state.ownerBatchPeak;
        const parallel=mode==='probe'&&policy==='auto';
        assert.equal(state.positions,16);
        assert.equal(state.stepErrors,0,'missing, reordered or off-owner Forge event');
        assert.equal(state.workerSteps,parallel?16:0);
        const window=stepWindow(before,state);
        const {handoffs}=window;
        const stepAndAmbient=checkStepWindow(window,parallel,true);
        assert.ok(Number.isSafeInteger(rounds)&&rounds>=0&&rounds<=handoffs);
        assert.ok(Number.isSafeInteger(peak)&&peak>=0&&peak<=4);
        if(parallel)assert.ok(rounds>0&&peak>0&&rounds*peak>=handoffs);
        else assert.equal(rounds,0);
        console.log(policy,action,'owner calls',handoffs,'rounds',rounds,'peak',peak,'worker cows',state.workerSteps);
        cases.push({policy,action,...window,stepAndAmbient,batched,rounds,peak,
            workers:state.workerSteps,errors:state.stepErrors,positions:state.positions});
    }
    return {idle,cases};
});
save();

import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [root,profile,mode='probe']=process.argv.slice(2);
assert.ok(['probe','guard','safe','off'].includes(mode));
const parallel=mode==='probe';
const {session,save,results}=lab(root,profile,mode,'physics');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const cells=[[-384,-384],[384,-384],[-384,384],[384,384]];
const ready=cells.map(([x,z],i)=>'execute if loaded '+x+' 75 '+z+' run say RF_READY_'+i);
const point=(x,y,z)=>[x,y,z].join(' ');
const report=['rfphysics report','regionforge status','regionforge regions'];
const parse=out=>({...nums(out),proof:out.split(/\r?\n/).find(s=>s.startsWith('RF_PHYSICS_RESULT '))});
const check=out=>out.includes('material=784 water=2352')&&out.includes('falling=0')&&out.includes('xp=192');
async function exercise({n,batch,until,delay}){
    if(mode==='safe'||mode==='off')await batch('regionforge '+mode);
    if(!n)await batch(cells.map(([x,z])=>'forceload add '+x+' '+z));
    await until(ready,s=>cells.every((v,i)=>s.includes('[Server] RF_READY_'+i)));
    if(!n){
        await batch(['rfphysics start',...cells.map(([x,z])=>'fill '+point(x,70,z)+' '+point(x+15,90,z+15)+' glass hollow')]);
        await batch(cells.map(([x,z],i)=>'fill '+point(x+1,85,z+1)+' '+point(x+14,85,z+14)+' '+['sand','red_sand','gravel','sand'][i]));
        await until('rfphysics report',s=>s.includes('material=784')&&s.includes('falling=0'));
        await batch(cells.map(([x,z])=>'fill '+point(x+1,74,z+1)+' '+point(x+14,74,z+14)+' water'));
        const summons=cells.flatMap(([x,z])=>Array.from({length:16},(_,i)=>
            'summon experience_orb '+point(x+4.5+i%4,92,z+4.5+Math.floor(i/4))+' {Value:3s,Tags:["rf_orb"]}'));
        assert.equal((await batch(summons)).match(/Summoned new /g)?.length,64);
        await delay(3100);
    }
    const output=await until(report,check,15000);
    const data=parse(output);
    console.log('phase',n,data.proof);
    assert.equal(data.errors,0);
    assert.equal(data.xp,192);
    if(!n){
        assert.equal(data.spawned,784);
        assert.equal(data.wrongOwner,0);
        assert.ok(data.sourceEvents>=100);
        if(parallel){
            assert.ok(data.fallingTicks>=784&&data.orbTicks>=64&&data.callbackPeak>=2&&data.entityPeak>=2);
            assert.ok(data.fluidCallbacks>=784&&data.blockCallbacks>=784&&data.callbackOwnerCalls>=784);
            assert.match(data.proof,/RegionForge-Region-/);
            assert.ok(data.sourcePeak>=2);
            assert.match(output,/worker=RegionForge-Region-/);
        }else{
            assert.equal(data.fallingTicks+data.orbTicks+data.fluidCallbacks+data.blockCallbacks,0);
            assert.match(data.proof,/threads=\[Server thread\]/);
            assert.equal(data.sourcePeak,1);
        }
    }
    return data;
}
await session(exercise);
await session(exercise);
assert.equal(results.runs[0].sources,results.runs[1].sources);
save();

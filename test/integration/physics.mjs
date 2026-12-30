import assert from 'node:assert/strict';
import fs from 'node:fs';
import {lab,nums} from './lab.mjs';
import {openTestSave} from './anvil.mjs';
import {savedBlock} from './saved-block.mjs';
const [root,profile,mode='probe']=process.argv.slice(2);
assert.ok(['probe','guard','safe','off'].includes(mode));
const parallel=mode==='probe';
const {session,save,results}=lab(root,profile,mode,'physics');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const cells=[[-384,-384],[384,-384],[-384,384],[384,384]];
const materials=['sand','red_sand','gravel','sand'];
const ready=cells.map(([x,z],i)=>'execute if loaded '+x+' 75 '+z+' run say RF_READY_'+i);
const point=(x,y,z)=>[x,y,z].join(' ');
const report=['rfphysics report','regionforge status','regionforge regions'];
const parse=out=>({...nums(out),proof:out.split(/\r?\n/).find(s=>s.startsWith('RF_PHYSICS_RESULT '))});
const check=out=>out.includes('material=784 water=2352')&&out.includes('falling=0')&&out.includes('xp=192');
function inspectGravity() {
    const {read}=openTestSave(fs.realpathSync(root),results.world);
    const saved={material:0,gaps:0,bases:0};
    for(const [index,[x,z]] of cells.entries()){
        const chunk=read('','region',x>>4,z>>4);
        for(let i=1;i<=14;i++)for(let j=1;j<=14;j++){
            const at=y=>savedBlock(chunk,x+i,y,z+j).Name;
            const instrumented=(i===3||i===11)&&(j===3||j===11);
            assert.equal(at(70),instrumented?'regionforgeprobe:fall_base':'minecraft:glass');
            assert.equal(at(71),'minecraft:'+materials[index]);
            assert.equal(at(84),instrumented?'regionforgeprobe:fall_gap':'minecraft:air');
            assert.equal(at(85),'minecraft:air');
            saved.material++;
            if(instrumented){saved.gaps++;saved.bases++}
        }
    }
    assert.deepEqual(saved,{material:784,gaps:16,bases:16});
    return saved;
}
async function exercise({n,batch,until,delay}){
    let landing;
    if(mode==='safe'||mode==='off')await batch('regionforge '+mode);
    if(!n)await batch(cells.map(([x,z])=>'forceload add '+x+' '+z));
    await until(ready,s=>cells.every((v,i)=>s.includes('[Server] RF_READY_'+i)));
    if(!n){
        await batch(['rfphysics start',...cells.map(([x,z])=>'fill '+point(x,70,z)+' '+point(x+15,90,z+15)+' glass hollow')]);
        await batch(['rffalling start',...cells.map(([x,z],i)=>'fill '+point(x+1,85,z+1)+' '+point(x+14,85,z+14)+' '+materials[i])]);
        await until('rfphysics report',s=>s.includes('material=784')&&s.includes('falling=0'));
        const lines=(await batch('rffalling report')).split(/\r?\n/).filter(s=>s.startsWith('RF_FALLING_RESULT '));
        assert.equal(lines.length,1);
        console.log(lines[0]);
        landing=nums(lines[0]);
        assert.ok(landing.starts>=16&&landing.supports>=16);
        assert.deepEqual(landing,{starts:landing.starts,supports:landing.supports,contexts:16,replacements:16,
            sites:16,pairErrors:0,wrongOwner:0});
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
        data.landing=landing;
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
for(let n=0;n<2;n++){
    await session(exercise);
    results.runs[n].savedGravity=inspectGravity();
}
assert.equal(results.runs[0].sources,results.runs[1].sources);
save();

// 84 separate channels per dimension. Verify all three outputs on every frame.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [root,profile,mode='probe']=process.argv.slice(2);
assert.ok(['probe','guard','safe'].includes(mode));
const {session,save,results}=lab(root,profile,mode,'circuits');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const dims=['overworld','the_nether','the_end'];
const cells=dims.flatMap(d=>[[-384,-384],[384,-384],[-384,384],[384,384]].map(([x,z])=>({x,z,p:'execute in minecraft:'+d+' '})));
const ready=cells.map(({x,z,p},i)=>p+'if loaded '+x+' 99 '+z+' run say RF_READY_'+i+'_OK');
const report=['rfcircuit report','regionforge status','regionforge regions'];
const read=out=>({...nums(out),proof:out.split(/\r?\n/).find(l=>l.startsWith('RF_CIRCUIT_RESULT '))});
async function exercise({n,batch,until,delay}){
    if(mode==='safe')await batch('regionforge safe');
    if(!n)await batch(cells.map(({x,z,p})=>p+'run forceload add '+x+' '+z));
    await until(ready,out=>cells.every((_,i)=>out.includes('RF_READY_'+i+'_OK')));
    const waves=[];
    const check=(r,on)=>{
        console.log(r.proof);
        assert.equal(r.missing+r.bad+r.wrong+r.errors,0,r.proof);
        for(const key of ['gates','dust','lamps'])assert.equal(r[key],on?252:0,r.proof);
    };
    if(!n){
        await batch(cells.map(({x,z,p})=>p+'run fill '+[x,98,z,x+15,101,z+15].join(' ')+' stone hollow'));
        const wave=async op=>{
            await batch('rfcircuit '+op);
            const out=await until(report,s=>s.includes('mode='+op+' frames=30'),5000);
            const r=read(out);
            check(r,op==='on');
            assert.ok(r.changes>0);
            waves.push(r);
        };
        await batch('rfcircuit repeaters');
        await delay(700);
        await wave('on');
        await wave('off');
        await batch('rfcircuit observers');
        await delay(700);
        await wave('pulse');
        await batch('rfcircuit repeaters');
        await delay(700);
        await wave('on');
        const final=waves.at(-1);
        if(mode==='probe'){
            assert.ok(final.circuitCallbacks>=252*7);
            assert.ok(final.callbackPeak>=2&&final.callbackOwnerCalls>=252*7);
            assert.ok(final.readers>=504&&final.overlap>=2);
            assert.match(final.proof,/RegionForge-Region-\d+, RegionForge-Region-\d+/);
        }else assert.equal(final.readers+final.circuitCallbacks,0);
    }
    await delay(650);
    const last=read(await batch(report));
    check(last,true);
    return {waves,last};
}
await session(exercise);
await session(exercise);
save();

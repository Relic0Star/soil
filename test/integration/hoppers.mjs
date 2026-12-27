import {lab,nums} from './lab.mjs';
import assert from 'node:assert/strict';
const [root,profile,mode='probe']=process.argv.slice(2);
assert.ok(['guard','probe','safe'].includes(mode));
const {session,save,results}=lab(root,profile,mode,'hoppers');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const cells=[[-384,-384],[384,-384],[-384,384],[384,384]];
const loaded=cells.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_PEN_'+i);
const query=['rfhopper report','regionforge status','regionforge regions'];
const ready=s=>s.includes('source=0 moving=0 output=1296 comparators=24 locked=0');
const read=out=>{
    const r={...nums(out),proof:out.split(/\r?\n/).find(l=>l.startsWith('RF_HOPPER_RESULT '))};
    console.log(r.proof);
    assert.equal(r.invalid+r.errors,0);
    return r;
};
async function exercise({n,batch,until,delay}){
    if(mode==='safe')await batch('regionforge safe');
    if(!n)await batch(cells.map(([x,z])=>'forceload add '+x+' '+z));
    await until(loaded,s=>cells.every((_,i)=>s.includes('RF_PEN_'+i)));
    let moved,locked;
    if(!n){
        await batch('rfhopper build');
        moved=read(await until(query,s=>s.includes('source=0 moving=0 output=1152 comparators=24 locked=0')&&s.includes('stages=8 '),12000));
        assert.equal(moved.stages,8);
        if(mode==='probe'){
            assert.ok(moved.hopperTransfers===144*9&&moved.hopperTicks>=144*9&&moved.hopperPeak>=2&&moved.hopperOwnerCalls>0);
            assert.ok(moved.hopperBuffered>0,'no notifications returned with the batch');
            assert.ok(moved.overlap>=2);
            assert.match(moved.proof,/RegionForge-Region-\d+, RegionForge-Region-\d+/);
        }else{
            assert.equal(moved.hopperTicks+moved.hopperTransfers,0);
            assert.match(moved.proof,/threads=\[Server thread\]/);
        }
        await batch('rfhopper lock');
        await delay(1250);
        locked=read(await batch(query));
        assert.match(locked.proof,/source=144 moving=0 output=1152 comparators=24 locked=144/);
        await batch('rfhopper unlock');
    }
    const final=read(await until(query,ready,12000));
    if(!n&&mode==='probe')assert.equal(final.hopperTransfers,144*11);
    return {moved,locked,final};
}
await session(exercise);
await session(exercise);
save();

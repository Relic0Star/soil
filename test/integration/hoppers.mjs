import {lab,nums} from './lab.mjs';
import {readFrozen} from './compat-activity.mjs';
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
    let moved,locked,activity;
    if(!n){
        await batch(['regionforge compat activity start','rfhopper build']);
        moved=read(await until(query,s=>s.includes('source=0 moving=0 output=1152 comparators=24 locked=0')&&s.includes('stages=8 '),12000));
        assert.equal(moved.stages,8);
        // Forge's attachment callback runs even if the listener returns no capability.
        // stock-hoppers.mjs covers actual transfer parallelism without a probe mod.
        assert.equal(moved.hopperTicks+moved.hopperTransfers,0);
        assert.equal(moved.overlap,1);
        assert.match(moved.proof,/threads=\[Server thread\]/);
        assert.equal(moved.joinedMachineTicks,0,'an injected cooldown tick must stay on its owner');
        await batch('rfhopper lock');
        await delay(1250);
        locked=read(await batch(query));
        assert.match(locked.proof,/source=144 moving=0 output=1152 comparators=24 locked=144/);
        await batch('rfhopper unlock');
    }
    const final=read(await until(query,ready,12000));
    if(!n){
        await batch('regionforge compat activity stop');
        activity=await readFrozen(batch);
        assert.equal(activity.head.dropped,0);
        assert.ok(activity.features.every(r=>r.unexpected===0&&r.failures===0));
        const success=activity.operations.filter(r=>r.feature==='hoppers'&&r.operation==='move');
        assert.equal(success.length,1);
        assert.equal(success[0].route,'OWNER');
        assert.equal(success[0].reason,'forge-inventory-owner');
        assert.equal(success[0].count,144*11);
        assert.equal(final.hopperTransfers,0);
        assert.equal(final.overlap,1);
        assert.match(final.proof,/threads=\[Server thread\]/);
    }
    return {moved,locked,final,activity};
}
await session(exercise);
await session(exercise);
save();

// Reentrant completion listeners must not cancel a stop or revive older jobs.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [dir,profile,mode]=process.argv.slice(2);
assert.ok(['guard','create'].includes(mode));
const {session,save,results}=lab(dir,profile,mode,'modes');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
await session(async ({batch,until,wait,text})=>{
    const here='-380 90 -380', command='rfblock modecheck '+here+' ';
    await batch('forceload add -380 -380');
    await until('execute if loaded '+here+' run say RF_ROOM',s=>s.includes('[Server] RF_ROOM'));
    await batch('setblock '+here+' barrel');
    const rounds=[],begin=text().length;
    for(const [index,policy] of ['auto','safe','auto'].entries()){
        const id='queued'+index;
        const start=await batch(['regionforge '+policy,command+id]);
        assert.ok(start.includes('independent=true '));
        await until('regionforge status',s=>nums(s).clockSteps>index&&nums(s).blockJobs===1&&nums(s).clockPending===1);
        const end=await batch('regionforge off');
        for(const key of ['block','clock']){
            assert.ok(end.includes('RF_MODE_RESULT_'+id+'_'+key+'_STOPPED_owner=true'),'lost job '+id+' '+key);
            assert.ok(end.includes('RF_MODE_NESTED_'+id+'_'+key+'_status=1_auto=0'),'nested mode change '+id+' '+key);
        }
        const state=await batch('regionforge status'),b=nums(state);
        assert.ok(state.includes('RegionForge enabled=false')&&state.includes('independent=false '));
        assert.equal(b.clockPending+b.blockJobs+b.residentCount+b.clockErrors,0);
        assert.equal(b.modeRejected,(index+1)*2);
        assert.ok(state.includes('changingMode=false '));
        rounds.push({policy,stopped:2,refused:2});
    }
    const blocked=await batch(command+'disabled');
    for(const key of ['block','clock'])assert.ok(blocked.includes('RF_MODE_RESULT_disabled_'+key+'_STOPPED_owner=true'));
    await batch(['regionforge auto',command+'resumed']);
    for(const key of ['block','clock'])await wait('RF_MODE_RESULT_resumed_'+key+'_COMMITTED_owner=true',begin,7000);
    const output=text().slice(begin);
    assert.equal((output.match(/RF_MODE_COMMIT_/g)||[]).length,2);
    assert.doesNotMatch(output,/RF_MODE_COMMIT_(queued|disabled)/);
    assert.equal((output.match(/RF_MODE_NESTED_/g)||[]).length,6);
    assert.equal((output.match(/RF_MODE_RESULT_/g)||[]).length,10);
    const cancelFrom=text().length;
    const held=await batch('rfblock cancelcheck '+here);
    assert.ok(held.includes('RF_CANCEL_PAUSED_calls=1_writes=0'),held.slice(-380));
    await wait('RF_CANCEL_DONE_CANCELLED_COMMITTED_calls=1_writes=1_owner=true',cancelFrom,5000);
    assert.equal((text().slice(cancelFrom).match(/RF_CANCEL_DONE_/g)||[]).length,1);
    const s=nums(await batch('regionforge status'));
    assert.equal(s.clockPending+s.clockErrors+s.blockJobs+s.blockJobErrors+s.errors,0);
    return {rounds,disabled:2,commits:2,results:10,pending:0,cancel:{calls:1,controlSteps:4,writes:1,owner:true}};
});
save();

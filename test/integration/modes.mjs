// Reentrant completion listeners must not cancel a stop or revive older jobs.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [dir,profile,mode]=process.argv.slice(2);
assert.ok(['guard','create','probe'].includes(mode));
const {session,save,results}=lab(dir,profile,mode,'modes');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
if(mode==='probe'){
    assert.deepEqual(results.mods,['regionforge-1.20.1-0.5.9.jar','regionforgeprobe.jar']);
    assert.deepEqual(results.policy,['trusted-mods=regionforgeprobe','workers=4','min-entities=4']);
}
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
    const report={rounds,disabled:2,commits:2,results:10,pending:0,cancel:{calls:1,controlSteps:4,writes:1,owner:true}};
    if(mode==='probe'){
        assert.equal(s.modeRejected,6);
        const from=text().length;
        await batch(['summon cow -380 91 -380 {NoAI:1b,NoGravity:1b,Tags:["rf_mode_batch"]}','rfblock modebatch']);
        await wait('RF_BATCH_POST ',from,8000);
        const state=await batch(['regionforge status','regionforge compat detail']);
        const attempts=text().slice(from).split(/\r?\n/).filter(line=>line.startsWith('RF_BATCH_'));
        assert.deepEqual(attempts,['RF_BATCH_PRE owner=true parallel=false primary=false result=0',
            'RF_BATCH_BODY owner=true parallel=true primary=true result=0',
            'RF_BATCH_POST owner=true parallel=false primary=false result=1']);
        assert.ok(state.includes(' mode=auto dimension=minecraft:overworld ') && state.includes('changingMode=false '));
        const after=nums(state);
        assert.equal(after.modeRejected,8);
        assert.ok(after.worldBatches>s.worldBatches);
        for(const [next,dim] of [['safe','off'],['off','disabled'],['auto','parallel']]){
            const out=await batch(['regionforge '+next,'regionforge compat detail']);
            assert.ok(out.includes(' mode='+next+' dimension=minecraft:overworld ') && out.includes(' dimensions='+dim+' '));
            assert.equal(nums(out).modeRejected,8);
        }
        report.batch={attempts,rejected:2,resumed:true};
    }
    await batch('forceload add 384 -380');
    await until('execute if loaded 384 90 -380 run say RF_FAR_ROOM',s=>s.includes('[Server] RF_FAR_ROOM'));
    report.waves=[];
    for(const disable of [true,false]){
        const before=nums(await batch(['regionforge auto','regionforge health'])),from=text().length;
        await batch('rfblock modewave '+disable);
        await wait('RF_MAIL_COMMIT x=24 ',from,6000);
        await wait('RF_MAIL_RETURN ',from,6000);
        const state=await batch(['regionforge status','regionforge health']),after=nums(state);
        const events=text().slice(from).split(/\r?\n/).filter(l=>l.startsWith('RF_MAIL_'));
        assert.ok(state.includes('RegionForge enabled='+!disable+' '));
        assert.equal(after.modCommitted-before.modCommitted,2);
        assert.equal(after.modPending+after.modErrors+after.clockPending+after.clockErrors,0);
        report.waves.push({disable,groups:after.modGroups-before.modGroups,gaps:after.gaps-before.gaps,events});
    }
    assert.deepEqual(report.waves,[true,false].map(disable=>({disable,groups:disable?0:2,gaps:0,
        events:['RF_MAIL_RETURN completed=0 owner=true',
            ...[-24,24].map(x=>'RF_MAIL_COMMIT x='+x+' local='+disable+' owner=true')]})));
    return report;
});
save();

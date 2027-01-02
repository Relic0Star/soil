// Two isolated 64-source queues exceed min-callbacks (64) but stay below min-batch (256).
// --single uses one sand queue. --mixed adds a 4-tick water queue beside two
// 144-tick queues. Only multi-worker safe may prepare the two larger queues.
// --future keeps a later lava tick in each water queue through the first save.
// --end checks that a delegated dimension still owns its single-worker queues.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {openTestSave} from './anvil.mjs';
import {page as activityPage,readFrozen} from './compat-activity.mjs';
import {checkFixture} from './forge-matrix.mjs';
import {lab,nums} from './lab.mjs';
import {savedBlock} from './saved-block.mjs';
import {preflight,replaceTestPolicy,restoreTestPolicy} from './test-policy.mjs';

const args=process.argv.slice(2),reticket=args.at(-1)==='--reticket';
if(reticket)args.pop();
const oneWorker=args.at(-1)==='--one-worker';
if(oneWorker)args.pop();
const [dir,tag,mode='auto',option,...extra]=args;
const single=option==='--single',mixed=option==='--mixed',future=option==='--future';
const inEnd=option==='--end',dimension=inEnd?'minecraft:the_end':'minecraft:overworld';
const scenario=single?'single':mixed?'mixed':future?'future':inEnd?'end':'pair';
assert.ok(dir && /^[a-z0-9-]{1,30}$/.test(tag??'') && !extra.length && ['auto','safe','off','baseline'].includes(mode)
    && (!(reticket || oneWorker) || mode!=='baseline')
    && (option===undefined || ((mode==='safe' || mode==='off' || oneWorker) && (single || mixed))
        || ((future || (inEnd && mode==='auto')) && oneWorker && reticket)),
    'node test/integration/small-queues.mjs <v2-main or clean> <fresh profile> [auto|safe|off|baseline] [--single|--mixed|--future|--end] [--one-worker] [--reticket]');
const root=fs.realpathSync(dir),file=name=>path.join(root,name),prefix='smallqueues';
const core='regionforge-1.20.1-0.5.9.jar',baseline=mode==='baseline',auto=mode==='auto';
const regionCallbacks=auto && !oneWorker,starts=oneWorker?3:2;
const hashes=baseline?{}:{[core]:createHash('sha256').update(fs.readFileSync(new URL('../../build/'+core,import.meta.url))).digest('hex')};
function check(policyActive=false){
    if(policyActive)assert.equal(fs.readFileSync(input('config/regionforge.properties'),'utf8'),'workers=1\n');
    else preflight(root);
    assert.deepEqual(checkFixture(root,'v2-main',core),hashes);
}
function input(name){
    const p=file(name),stat=fs.lstatSync(p);
    assert.ok(stat.isFile() && stat.nlink===1 && fs.realpathSync(p)===p,name);
    return p;
}
input('.regionforge-test-only');
check();
const original=fs.readFileSync(input('server.properties')),agreement=fs.readFileSync(input('eula.txt'));
assert.match(agreement.toString(),/^eula=true\s*$/mi);
const existing=name=>fs.lstatSync(file(name),{throwIfNoEntry:false});
const world='rf-'+prefix+'-'+tag,log='test-results/'+world;
assert.ok(!existing('test-results') || existing('test-results').isDirectory());
for(const name of [world,log+'.log',log+'-1.log',log+'.json',...(oneWorker?[log+'-2.log']:[])])
    assert.ok(!existing(name),'Use a fresh profile: '+name);

const widths=single?[8]:mixed?[12,12,2]:[8,8];
const pools=widths.map((width,i)=>{
    // Keep both lava pools in the same loading neighbourhood. One must not fire while the other loads.
    const cx=32+i*(future?1:16),lo=(16-width)/2;
    return {cx,cz:32,x:cx*16,z:512,lo,hi:15-lo,width};
});
const execute=inEnd?'execute in '+dimension+' ':'execute ',local=inEnd?execute+'run ':'';
const ready=pools.map(({x,z},i)=>execute+'if loaded '+x+' 80 '+z+' run say RF_READY_'+i+'_OK');
const inside=({x,z,lo,hi},y,block)=>local+'fill '+[x+lo,y,z+lo,x+hi,y,z+hi].join(' ')+' '+block;
const filled=s=>[...s.matchAll(/Successfully filled (\d+) block/g)].map(m=>Number(m[1]));
const time='time query gametime',times=s=>[...s.matchAll(/The time is (\d+)/g)].map(m=>Number(m[1]));
const activity='regionforge compat activity';
async function exercise({n,batch,until}){
    async function status(command='status'){
        if(baseline)return null;
        const out=await batch(['regionforge '+command,'regionforge compat detail']);
        const enabled=mode!=='off',guard=auto?(oneWorker?'single-worker':'open'):enabled?'off':'disabled';
        assert.ok(out.includes(' mode='+mode+' dimension=minecraft:overworld '));
        assert.ok(out.includes('RegionForge enabled='+enabled+' dimensions='+(auto?'parallel':guard)+' regions='+(enabled && !oneWorker)+' '));
        assert.ok(out.includes('liveGuard='+guard+' scheduledCallbacks='+regionCallbacks+' '));
        const s=nums(out);
        for(const key of ['errors','clockErrors','modErrors','decodeErrors','modeRejected'])assert.equal(s[key],0,key);
        for(const [key,value] of Object.entries(s))if(/Errors$/.test(key))assert.equal(value,0,key);
        if(oneWorker)assert.equal(s.workers,1);
        if(regionCallbacks){
            const size=Math.max(4,s.cellChunks);
            assert.ok(s.workers>=2 && Math.floor(pools[1].cx/size)-Math.floor(pools[0].cx/size)>1,'Overlapping callback cells');
        }
        return s;
    }
    async function waitTicks(at,count){
        assert.ok(Number.isSafeInteger(at));
        return times(await until(time,s=>times(s)[0]>=at+count))[0];
    }
    const initial=await status(mode);
    if(n && !baseline)await batch(activity+' start');
    let transfer;
    // The vanilla loaded predicate checks entity ticking. It cannot prove eviction from memory.
    const noTickets=/No force loaded chunks|No chunks are marked for force loading/i;
    const marker=n?'RF_COLD_':'RF_NO_TICKET_';
    const absent=pools.map(({x,z},i)=>execute+'unless loaded '+x+' 80 '+z+' run say '+marker+i+'_OK');
    const missing=out=>pools.every((_,i)=>out.includes('[Server] '+marker+i+'_OK'));
    if(n && reticket){
        const out=await batch([activity+' json 1',local+'forceload query',...absent,time]);
        const {head:active}=activityPage(out,1,true);
        assert.ok(missing(out),'recording must start before enabling target ticks');
        assert.match(out,noTickets);
        assert.ok(active.startedMs>0 && active.dropped===0);
        transfer={startedMs:active.startedMs,notTickingAt:times(out)[0],noTickets:true,targets:pools.length};
    }
    if(!n || reticket)await batch(pools.map(({x,z})=>local+'forceload add '+x+' '+z));
    await until(ready,out=>pools.every((_,i)=>out.includes('[Server] RF_READY_'+i+'_OK')));
    if(!n){
        // Seed separately so an earlier parallel wave cannot account for the process-wide peak.
        for(const pool of pools){
            const {x,z,lo,hi,width}=pool;
            const base=single?inside(pool,79,'stone'):
                local+'fill '+[x+lo-1,79,z+lo-1,x+hi+1,81,z+hi+1].join(' ')+' glass outline';
            assert.deepEqual(filled(await batch(base)),[single?64:3*(width+2)**2-width**2]);
            if(future){
                // Settle the light change before the checkpoint so it cannot mask a missed dirty mark.
                assert.deepEqual(filled(await batch('fill '+[x+7,85,z+7,x+9,87,z+9].join(' ')+' glass')),[27]);
                await batch('setblock '+[x+8,86,z+8].join(' ')+' lava');
            }
            assert.deepEqual(filled(await batch(inside(pool,80,single?'sand':'water'))),[width**2]);
            await waitTicks(times(await batch(time))[0],50);
        }
    }
    const before=n?initial:await status();
    if(before)assert.equal(before.callbackPeak,0,'Unexpected callbacks before the measured wave');
    let at,writes;
    if(future && n===1){
        // Loading can dirty a chunk. Establish a clean checkpoint before the pending lava fires.
        const checkpoint=await batch([time,'save-all flush',activity+' json 1',time]);
        assert.match(checkpoint,/Saved the game/);
        const {head,features}=activityPage(checkpoint,1,true);
        assert.equal(head.startedMs,transfer.startedMs);
        const scheduled=features.find(f=>f.feature==='scheduled');
        for(const key of ['owner','region','dimension','clockApplied','handoff','unexpected','failures'])
            assert.equal(scheduled[key],0,'scheduled activity before reload checkpoint: '+key);
        [at]=times(checkpoint);
        assert.deepEqual(times(checkpoint),[at,at],'reload checkpoint split across world ticks');
    }else if(n){
        [at]=times(await batch(time));
    }else{
        if(!baseline)await batch(activity+' start');
        const floors=pools.map(p=>inside(p,79,single?'andesite':'white_stained_glass'));
        const sample=baseline?[]:['regionforge writes'];
        const lava=future?pools.map(({x,z})=>'setblock '+[x+8,85,z+8].join(' ')+' white_stained_glass'):[];
        const checkpoint=await batch([time,...floors,...lava,...sample,'save-all flush',...sample,time]);
        assert.deepEqual(filled(checkpoint),widths.map(w=>w*w));
        assert.match(checkpoint,/Saved the game/);
        [at]=times(checkpoint);
        assert.deepEqual(times(checkpoint),[at,at],'checkpoint split across world ticks');
        if(!baseline){
            const rows=checkpoint.split('Saved the game').map(part=>{
                const lines=part.split(/\r?\n/).filter(line=>line.includes('flush active='));
                assert.equal(lines.length,1,'expected one writer sample on each side of the checkpoint');
                const active=lines[0].match(/\bflush active=(true|false) /)?.[1];
                assert.ok(active && (regionCallbacks || active==='false'));
                const {writeBatches,chunksWritten,writePeak,writeInline,writeErrors}=nums(lines[0]);
                assert.equal(writeErrors,0);
                return {active:active==='true',writeBatches,chunksWritten,writePeak,writeInline,writeErrors};
            });
            assert.equal(rows.length,2);
            assert.equal(rows[0].active,rows[1].active);
            for(const key of ['writeBatches','chunksWritten','writePeak','writeInline']){
                const [a,b]=rows.map(r=>r[key]);
                assert.ok(Number.isSafeInteger(a) && a>=0 && Number.isSafeInteger(b) && b>=a,key);
                if(!rows[0].active)assert.equal(b,a,key);
            }
            writes={before:rows[0],after:rows[1]};
        }
    }
    // Water is due at +5, overworld lava at +30. Withdraw tickets between the deadlines.
    const end=await waitTicks(at,future?(n?40:8):20);
    if(reticket && n<starts-1){
        await batch(pools.map(({x,z})=>local+'forceload remove '+x+' '+z));
        const gone=await until([...absent,time],missing);
        const removedAt=times(gone)[0];
        assert.ok(removedAt>=end);
        if(future && !n)assert.ok(removedAt<at+30,'lava deadline reached before withdrawing tickets');
        await waitTicks(removedAt,4);
        const again=await batch([local+'forceload query',...absent,time]);
        assert.match(again,noTickets);
        assert.ok(missing(again) && times(again)[0]>=removedAt+4);
        const stillNotTickingAt=times(again)[0];
        const beforeFlushTick=await waitTicks(stillNotTickingAt,40);
        transfer={...transfer,removedAt,stillNotTickingAt,beforeFlushTick,noTickets:true,targets:pools.length};
    }
    if(baseline)return {at,end};
    await batch(activity+' stop');
    const {head,features,operations}=await readFrozen(batch);
    assert.ok(head.startedMs>0 && head.dropped===0 && features.every(f=>f.unexpected===0 && f.failures===0));
    const dispatch=operations.filter(o=>o.feature==='scheduled' && o.operation.startsWith('dispatch-'));
    const wave=single?['dispatch-block','minecraft:sand','OWNER',64]:
        ['dispatch-fluid','minecraft:water',regionCallbacks?'REGION':'OWNER',mixed?292:128];
    const lavaWave=future && n===1;
    const expectedDispatch=lavaWave?[['dispatch-fluid','minecraft:lava','OWNER',pools.length]]:n?[]:[wave];
    assert.deepEqual(dispatch.map(o=>[o.operation,o.subject,o.route,o.count]),expectedDispatch,
        'missing, duplicate or replayed callbacks');
    const queues=operations.filter(o=>o.feature==='scheduled' && o.operation.startsWith('queue-'));
    const marks=[single?'queue-block':'queue-fluid',dimension,'OWNER','marked-dirty',pools.length];
    assert.deepEqual(queues.map(o=>[o.operation,o.subject,o.route,o.reason,o.count]),
        !n || lavaWave?[marks]:[],'queue save decisions differ');
    const after=await status(),parallel=regionCallbacks && !n,prepared=mixed && !oneWorker && mode==='safe' && !n;
    const expected={blockTicks:0,fluidTicks:prepared?288:0,groups:prepared?2:0,callbackBatches:parallel?1:0,callbackGroups:parallel?2:0,
        blockCallbacks:0,circuitCallbacks:0,fluidCallbacks:parallel?128:0};
    const delta=Object.fromEntries(Object.keys(expected).map(k=>[k,after[k]-before[k]]));
    assert.deepEqual(delta,expected,'callback wave or queue preparation differs');
    if(oneWorker || single || mixed || mode==='off')assert.equal(after.regionBatches-before.regionBatches,prepared?1:0,'unexpected preparation batches');
    assert.equal(after.callbackPeak,parallel?2:0,'expected overlap only in the auto checkpoint wave');
    if(n)for(const key of Object.keys(expected))assert.equal(after[key],0,'replay before observation: '+key);
    if(inEnd){
        const clocks=operations.filter(o=>o.feature==='dimensions' && o.operation==='level-clock' && o.subject===dimension);
        assert.deepEqual(clocks.map(o=>[o.route,o.reason]),[['DIMENSION','dimension-worker']]);
        assert.ok(clocks[0].count>=end-(transfer.notTickingAt??at),'missing delegated End ticks');
        transfer.dimensionClock=clocks[0];
    }
    if(reticket && n){
        assert.equal(transfer.startedMs,head.startedMs,'activity window changed during reload');
        const clock=operations.filter(o=>o.feature==='dimensions' && o.operation==='level-clock'
            && o.route==='OWNER' && o.subject==='minecraft:overworld').reduce((sum,o)=>sum+o.count,0);
        assert.ok(transfer.notTickingAt<=at && head.elapsedMs>0 && clock>=end-transfer.notTickingAt,
            'activity must cover the overworld ticks through reloading');
        transfer.clock=clock;
    }
    return {at,end,delta,peak:after.callbackPeak,dispatch,queues,writes,...(reticket?{transfer}:{})};
}

function audit(pendingLava){
    const disk=openTestSave(root,world);
    return pools.map(({cx,cz,x,z,lo,hi})=>{
        const c=disk.read(inEnd?'DIM1':'','region',cx,cz);
        assert.deepEqual([c.xPos,c.zPos],[cx,cz]);
        for(let dx=0;dx<16;dx++)for(let dz=0;dz<16;dz++)for(let y=79;y<=81;y++){
            const inner=dx>=lo && dx<=hi && dz>=lo && dz<=hi;
            const shell=dx>=lo-1 && dx<=hi+1 && dz>=lo-1 && dz<=hi+1;
            let name='air';
            if(single){
                if(inner && y<81)name=y===79?'andesite':'sand';
            }else if(shell){
                name=!inner || y===81?'glass':y===79?'white_stained_glass':'water';
            }
            const block=savedBlock(c,x+dx,y,z+dz);
            assert.equal(block.Name,'minecraft:'+name,[x+dx,y,z+dz].join(','));
            if(name==='water')assert.equal(block.Properties.level,'0');
        }
        assert.ok(Array.isArray(c.block_ticks) && Array.isArray(c.fluid_ticks));
        const last=c.LastUpdate[0]*2**32+(c.LastUpdate[1]>>>0);
        assert.ok(Number.isSafeInteger(last));
        if(future){
            const lava=savedBlock(c,x+8,86,z+8);
            assert.deepEqual([lava.Name,lava.Properties.level],['minecraft:lava','0']);
            assert.equal(savedBlock(c,x+8,85,z+8).Name,'minecraft:white_stained_glass');
            if(pendingLava){
                const t=c.fluid_ticks[0];
                assert.equal(c.fluid_ticks.length,1);
                assert.deepEqual([t.i,t.x,t.y,t.z,t.p],['minecraft:lava',x+8,86,z+8,0]);
                assert.ok(Number.isSafeInteger(t.t) && t.t>0);
            }
        }
        return {cx,cz,last,blocks:c.block_ticks.length,fluids:c.fluid_ticks.length,
            delays:[...new Set(c.fluid_ticks.map(t=>t.t))],blockDelays:[...new Set(c.block_ticks.map(t=>t.t))]};
    });
}

let report;
if(oneWorker)replaceTestPolicy(root,['workers=1']);
try{
    const {session,results,save}=lab(root,tag,mode,prefix);
    assert.deepEqual(results.sha256,hashes);
    assert.equal(results.world,world);
    results.scenario=scenario;
    if(reticket)results.reticket=true;
    for(let n=0;n<starts;n++){
        await session(exercise);
        check(oneWorker);
        const run=results.runs[n];
        const pendingLava=future && n===0;
        run.chunks=audit(pendingLava);
        if(n){
            const prev=results.runs[n-1];
            assert.ok((run.transfer?.notTickingAt??run.at)>=Math.max(prev.transfer?.beforeFlushTick??prev.end,
                ...prev.chunks.map(c=>c.last)),'game time went backwards across a restart');
        }
        console.log('SMALL_QUEUE_EVIDENCE '+JSON.stringify({mode,scenario,n,...run}));
        for(const c of run.chunks){
            assert.ok(c.last>results.runs[0].at && !c.blocks && c.fluids===(pendingLava?1:0),
                'stale checkpoint or pending ticks in '+c.cx+','+c.cz);
            if(pendingLava)assert.equal(c.last+c.delays[0],run.at+30,'lava deadline shifted');
            if(reticket && (!n || (future && n===1))){
                assert.ok(c.last<run.transfer.beforeFlushTick,'save not observed before pre-flush cutoff');
                if(n)assert.ok(c.last>run.at,'lava consumption was not saved after the reload checkpoint');
            }
            if(n)assert.ok(c.last>=results.runs[n-1].chunks.find(q=>q.cx===c.cx && q.cz===c.cz).last);
        }
    }
    report=save;
}finally{
    try{
        fs.writeFileSync(input('server.properties'),original);
        assert.deepEqual(fs.readFileSync(input('server.properties')),original);
        assert.deepEqual(fs.readFileSync(input('eula.txt')),agreement);
    }finally{
        if(oneWorker)restoreTestPolicy(root);
    }
}
check();
report();

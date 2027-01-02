// node test/integration/create-production.mjs <marked v2-create fixture> <fresh prefix> baseline|strict
// node test/integration/create-production.mjs compare <baseline.json> <strict.json>
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {lab,nums} from './lab.mjs';
import {checkFixture,expectedMods} from './forge-matrix.mjs';
import {core,cells,verifyPolicy} from './forge-logistics.mjs';
import {reloadInventoryChunks} from './inventory-pack.mjs';
import {savedBlock} from './saved-block.mjs';
import {preflight} from './test-policy.mjs';

const ids='balm clumps create farmersdelight ferritecore flywheel jade kuma_api mixinextras modernfix ponder waystones'.split(' ');
const lines=cells.map(({id,x,z})=>{
    const at=(dx,y,dz=6)=>[x+dx,y,z+dz];
    return {id,x,z,source:at(15,83),feed:at(15,82),mill:at(16,82),drain:at(16,81),
        sink:at(15,81),motor:at(16,81,5),cog:at(16,82,5)};
});
const pos=p=>p.join(' ');
const source=([X,Y,Z])=>({X,Y,Z});
const set=(p,state)=>'setblock '+pos(p)+' '+state;
const motor='create:creative_motor[facing=up]',cog='create:cogwheel[axis=y]',mill='create:millstone';
const barrel='minecraft:barrel',hopper='minecraft:hopper';
const rock='minecraft:cobblestone',gravel='minecraft:gravel';

// Only the input barrel is seeded. Hoppers cross the chunk boundary in both directions.
function setup(c) {
    return [set(c.sink,barrel),set(c.drain,hopper+'[facing=west]'),set(c.mill,mill),
        set(c.motor,motor),set(c.cog,cog),set(c.feed,hopper+'[facing=east]'),
        set(c.source,barrel+'{Items:[{Slot:0b,id:"'+rock+'",Count:2b,tag:{lane:'+c.id+'}}]}')];
}

async function reach(until,conditions) {
    const markers=conditions.map((_,i)=>'RF_MILL_'+i+'_OK');
    await until(conditions.map((s,i)=>'execute '+s+' run say '+markers[i]),
        out=>markers.every(m=>out.includes('[Server] '+m)),45000);
}

function conditions(c,stage) {
    const finished=stage==='finished',paused=stage==='paused';
    const block=(p,state)=>'if block '+pos(p)+' '+state;
    const input=pos(c.mill)+' InputInventory.Items';
    const sink=pos(c.sink)+' Items';
    return [
        block(c.motor,motor+'{Speed:16.0f}')+' '+(paused
            ?block(c.cog,'air')+' '+block(c.mill,mill+'{Speed:0.0f}')+' unless data block '+pos(c.mill)+' Source'
            :block(c.cog,cog+'{Speed:16.0f,Source:'+JSON.stringify(source(c.motor))+'}')+' '+
                block(c.mill,mill+'{Speed:-16.0f,Source:'+JSON.stringify(source(c.cog))+'}')),
        (finished?'unless data block '+input+'[0]':'if data block '+input+
            '[{Slot:0,id:"'+rock+'",Count:1b,tag:{lane:'+c.id+'}}]')+
            ' unless data block '+pos(c.mill)+' OutputInventory.Items[0]',
        'if data block '+sink+'[{Slot:0b,id:"'+gravel+'",Count:'+(finished?2:1)+'b}] unless data block '+sink+'[1]',
        [c.source,c.feed,c.drain].map(p=>'unless data block '+pos(p)+' Items[0]').join(' ')
    ];
}

function verifyTimers(timers,paused=false) {
    assert.equal(timers.length,lines.length);
    for(const t of timers) {
        assert.ok(Number.isSafeInteger(t)&&t>0&&t<250,'Expected a partially milled second input');
        if(paused)assert.ok(t>=100&&t<=190,'Cut the drive well inside the second grind');
    }
}

function verifyResume(paused,{ticks,timers}) {
    verifyTimers(timers);
    assert.ok(Number.isSafeInteger(ticks)&&ticks>=20);
    // At 16 RPM the 250-unit recipe advances once per game tick. Allow the
    // drive to attach and the console batch to straddle a tick boundary.
    for(const [i,t] of timers.entries()) {
        const progress=paused[i]-t;
        assert.ok(progress>=ticks-8&&progress<=ticks+1,
            'Mill '+i+' advanced '+progress+' units over '+ticks+' game ticks after reconnect');
    }
}

const timerQueries=lines.map(c=>'data get block '+pos(c.mill)+' Timer');
function readTimers(out) {
    const readings=lines.map(c=>{
        const prefix=c.mill.join(', ')+' has the following block data: ';
        const row=out.split(/\r?\n/).find(l=>l.includes(prefix));
        assert.ok(row,'Missing timer at '+pos(c.mill));
        return Number(row.split(prefix)[1]);
    });
    verifyTimers(readings);
    return readings;
}

function verifyGuards(policy,counters) {
    verifyPolicy(policy,ids.length,'strict');
    for(const row of policy)assert.deepEqual(row.blockedBy,ids,row.feature);
    assert.deepEqual(counters,{errors:0,hopperTransfers:0,joinedMachineTicks:0});
}

async function review(batch,baseline) {
    const loaded=await batch('forge mods');
    assert.ok(loaded.includes(' : create (6.0.8)'));
    assert.deepEqual([...loaded.matchAll(/ : ([a-z0-9_]+) \(/g)].map(m=>m[1]).sort(),
        [...ids,'forge','minecraft',...(baseline?[]:['regionforge'])].sort());
    if(baseline)return null;
    const [head,...rows]=(await batch('regionforge compat report 1')).split(/\r?\n/)
        .filter(l=>l.includes('{"type":"compat')).map(l=>JSON.parse(l.slice(l.indexOf('{"type":"compat'))));
    assert.deepEqual([head.type,head.mode,head.profile,head.entries,head.liveGuard],
        ['compat','auto','strict',ids.length,'unreviewed-mods']);
    const policy=rows.filter(r=>r.type==='compat_feature');
    verifyPolicy(policy,ids.length,'strict');
    return policy;
}

async function exercise({batch,until,n},baseline,previous) {
    const policy=await review(batch,baseline);
    if(!n)await batch(lines.map(({x,z})=>'forceload add '+[x,z,x+31,z+15].join(' ')));
    await reach(until,lines.map(c=>'if loaded '+pos(c.feed)+' if loaded '+pos(c.mill)));
    const check=stage=>reach(until,lines.flatMap(c=>conditions(c,stage)));
    const clock='time query gametime';
    const time=out=>Number(out.match(/The time is (\d+)/)?.[1]);
    const waitTicks=async ticks=>{
        const start=time(await batch(clock));
        assert.ok(Number.isSafeInteger(start));
        return time(await until(clock,out=>time(out)-start>=ticks))-start;
    };
    if(!n) {
        await batch(lines.flatMap(setup));
        await check('running');
        await waitTicks(70);
        await batch(lines.map(c=>set(c.cog,'air')));
    }
    await check('paused');
    const pausedTimers=readTimers(await batch(timerQueries));
    verifyTimers(pausedTimers,true);
    if(n)assert.deepEqual(pausedTimers,previous,'Progress changed across restart');
    const pausedTicks=await waitTicks(40);
    await check('paused');
    assert.deepEqual(readTimers(await batch(timerQueries)),pausedTimers,'Unpowered mill advanced');
    let reloadedChunks=0,resume=null;
    if(!n) {
        reloadedChunks=await reloadInventoryChunks(batch,until,true);
        await check('paused');
        assert.deepEqual(readTimers(await batch(timerQueries)),pausedTimers,'Progress changed across chunk reload');
    } else {
        const start=time(await batch([clock,...lines.map(c=>set(c.cog,cog))]));
        assert.ok(Number.isSafeInteger(start));
        const sample=await until([...timerQueries,clock],out=>time(out)-start>=20);
        resume={ticks:time(sample)-start,timers:readTimers(sample)};
        verifyResume(pausedTimers,resume);
        await check('running');
        await check('finished');
    }
    let counters=null;
    if(!baseline) {
        const {errors,hopperTransfers,joinedMachineTicks}=nums(await batch('regionforge status'));
        counters={errors,hopperTransfers,joinedMachineTicks};
        verifyGuards(policy,counters);
    }
    return {policy,counters,pausedTicks,pausedTimers,reloadedChunks,resume};
}

export function verifyAudit(audit,stage) {
    assert.ok(['paused','finished'].includes(stage));
    const paused=stage==='paused';
    assert.deepEqual(audit,{stage,chunks:8,lines:lines.map(({id})=>({
        id,motor:16,cog:paused?null:16,mill:paused?0:-16,
        source:[],feed:[],input:paused?[{Slot:0,id:rock,Count:1,tag:{lane:id}}]:[],
        output:[],drain:[],sink:[{Slot:0,id:gravel,Count:paused?1:2}]
    }))});
}

// Inspect both saved block states and block entities. Keep timing separate from the
// material comparison because console polling can cut the drive on different ticks.
function auditSave(save,stage,pausedTimers) {
    const chunks=new Map(),paused=stage==='paused';
    function at(p,block,entity=block) {
        const [x,y,z]=p,key=[x>>4,z>>4].join(',');
        if(!chunks.has(key))chunks.set(key,save.read('','region',x>>4,z>>4));
        const chunk=chunks.get(key);
        assert.equal(savedBlock(chunk,x,y,z).Name,block,pos(p));
        const matches=chunk.block_entities.filter(b=>b.x===x&&b.y===y&&b.z===z);
        assert.equal(matches.length,entity?1:0,pos(p));
        if(entity)assert.equal(matches[0].id,entity,pos(p));
        return matches[0];
    }
    const evidence=lines.map(c=>{
        const machine=at(c.mill,mill);
        assert.equal(machine.InputInventory.Size,1);
        assert.equal(machine.OutputInventory.Size,9);
        assert.equal(machine.Timer,paused?pausedTimers[c.id]:0,pos(c.mill));
        const gear=paused?at(c.cog,'minecraft:air',null):at(c.cog,'create:cogwheel','create:simple_kinetic');
        assert.deepEqual(machine.Source,paused?undefined:source(c.cog),pos(c.mill));
        if(!paused)assert.deepEqual(gear.Source,source(c.motor),pos(c.cog));
        return {id:c.id,motor:at(c.motor,'create:creative_motor','create:motor').Speed,
            cog:gear?.Speed??null,mill:machine.Speed,source:at(c.source,barrel).Items,
            feed:at(c.feed,hopper).Items,input:machine.InputInventory.Items,output:machine.OutputInventory.Items,
            drain:at(c.drain,hopper).Items,sink:at(c.sink,barrel).Items};
    });
    for(const chunk of save.entityChunks())for(const e of chunk.Entities)
        if(e.id==='minecraft:item')assert.ok(![rock,gravel].includes(e.Item?.id),'Dropped production material');
    const audit={stage,chunks:chunks.size,lines:evidence};
    verifyAudit(audit,stage);
    return audit;
}

function verifyRuns(report) {
    assert.equal(report.runs.length,2);
    for(const [n,r] of report.runs.entries()) {
        verifyAudit(r.audit,n?'finished':'paused');
        verifyTimers(r.pausedTimers,true);
        if(n)verifyResume(r.pausedTimers,r.resume);
        else assert.equal(r.resume,null);
        assert.ok(Number.isSafeInteger(r.pausedTicks)&&r.pausedTicks>=40);
        assert.equal(r.reloadedChunks,n?0:8);
        if(report.mode==='baseline')assert.deepEqual([r.policy,r.counters],[null,null]);
        else verifyGuards(r.policy,r.counters);
    }
    assert.deepEqual(report.runs[0].pausedTimers,report.runs[1].pausedTimers);
}

export function compare(base,strict) {
    assert.deepEqual([base.mode,strict.mode],['baseline','strict']);
    const {[core]:soil,...pack}=strict.sha256;
    assert.deepEqual(Object.keys(pack).sort(),expectedMods('v2-create').map(m=>m.filename).sort());
    for(const hash of [soil,...Object.values(pack)])assert.match(hash,/^[0-9a-f]{64}$/);
    assert.deepEqual(base.sha256,pack);
    verifyRuns(base);
    verifyRuns(strict);
    assert.deepEqual(strict.runs.map(r=>r.audit),base.runs.map(r=>r.audit));
}

async function run(folder,profile,mode) {
    assert.match(profile,/^[a-z0-9-]{1,30}$/);
    assert.ok(['baseline','strict'].includes(mode));
    const root=fs.realpathSync(folder),file=p=>path.join(root,p);
    const inspect=()=>{
        preflight(root);
        for(const name of ['server.properties','eula.txt']) {
            const stat=fs.lstatSync(file(name));
            assert.ok(stat.isFile()&&stat.nlink===1);
        }
        return checkFixture(root,'v2-create',core,'regionforgeprobe.jar');
    };
    const hashes=inspect(),baseline=mode==='baseline';
    if(baseline)assert.ok(!Object.hasOwn(hashes,core),'Use only the eight locked mods in the baseline');
    else assert.equal(hashes[core],crypto.createHash('sha256')
        .update(fs.readFileSync(new URL('../../build/'+core,import.meta.url))).digest('hex'));
    if(fs.existsSync(file('test-results'))) {
        assert.ok(fs.lstatSync(file('test-results')).isDirectory());
        for(const suffix of ['.log','-1.log','.json'])
            assert.ok(!fs.existsSync(file('test-results/rf-createproduction-'+profile+suffix)),'Use a fresh profile');
    }
    const {openTestSave}=await import('./anvil.mjs');
    const props=file('server.properties'),original=fs.readFileSync(props);
    try {
        const {session,save,results}=lab(root,profile,mode,'createproduction');
        assert.deepEqual(results.sha256,hashes);
        for(const stage of ['paused','finished']) {
            assert.deepEqual(inspect(),hashes);
            await session(context=>exercise(context,baseline,results.runs[0]?.pausedTimers));
            const row=results.runs.at(-1);
            row.audit=auditSave(openTestSave(root,results.world),stage,row.pausedTimers);
            console.log('Checked Create production',mode,stage,JSON.stringify(row.audit));
        }
        verifyRuns(results);
        save();
    } finally {
        const stat=fs.lstatSync(props);
        assert.ok(stat.isFile()&&stat.nlink===1);
        fs.writeFileSync(props,original);
    }
}

if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)) {
    const [folder,profile,mode,...extra]=process.argv.slice(2);
    assert.ok(folder&&profile&&mode&&!extra.length,'Expected <fixture> <prefix> baseline|strict or compare <baseline.json> <strict.json>');
    if(folder==='compare') {
        const read=f=>JSON.parse(fs.readFileSync(f,'utf8'));
        compare(read(profile),read(mode));
        console.log('PASS Create production baseline and strict, 4 paused mills, 8 gravel delivered');
    } else await run(folder,profile,mode);
}

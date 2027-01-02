// node test/integration/compat-activity.mjs <marked fixture> <fresh prefix> auto|probe|guard|create|clocks
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {fileURLToPath} from 'node:url';
import {lab,nums} from './lab.mjs';
import {checkFixture} from './forge-matrix.mjs';
import {preflight,replaceTestPolicy,restoreTestPolicy} from './test-policy.mjs';

const command='regionforge compat activity';
const keys=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires'];
const routes={REGION:'region',DIMENSION:'dimension',CLOCK_APPLIED:'clockApplied',OWNER:'owner',HANDOFF:'handoff',
    UNEXPECTED:'unexpected'};
const fields=[...Object.values(routes),'failures','handoffNanos'];
const natural=value=>Number.isSafeInteger(value)&&value>=0;
const parse=output=>output.split(/\r?\n/).filter(line=>line.includes('{"type":"compat_'))
    .map(line=>JSON.parse(line.slice(line.indexOf('{"type":"compat_'))));

export function page(output,n,recording,dimension='minecraft:overworld') {
    const [head,...rows]=parse(output);
    assert.equal(head?.type,'compat_activity');
    assert.equal(head.schema,1);
    assert.equal(head.scope,'server');
    assert.equal(head.gateDimension,dimension);
    assert.equal(head.maxEntries,256);
    assert.equal(head.recording,recording);
    for(const key of ['startedMs','elapsedMs','dropped','entries'])assert.ok(natural(head[key]),key);
    assert.ok(head.entries<=head.maxEntries);
    assert.equal(head.page,n);
    assert.equal(head.pages,Math.max(1,Math.ceil(head.entries/8)));
    assert.ok(n<=head.pages);
    assert.equal(head.nextPage,n<head.pages?n+1:0);
    const features=rows.filter(r=>r.type==='compat_activity_feature');
    const operations=rows.filter(r=>r.type==='compat_operation');
    assert.equal(features.length+operations.length,rows.length);
    assert.deepEqual(features.map(f=>f.feature),n===1?keys:[]);
    for(const f of features) {
        assert.equal(typeof f.eligibleNow,'boolean');
        for(const key of fields)assert.ok(natural(f[key]),f.feature+'.'+key);
    }
    assert.equal(operations.length,Math.min(8,head.entries-8*(n-1)));
    return {head,features,operations};
}

export async function readFrozen(batch) {
    const fetch=async n=>page(await batch(command+' json '+n),n,false);
    const {head,features,operations}=await fetch(1);
    for(let n=2;n<=head.pages;n++) {
        const next=await fetch(n);
        assert.deepEqual(next.head,{...head,page:n,nextPage:n<head.pages?n+1:0});
        operations.push(...next.operations);
    }
    assert.equal(operations.length,head.entries);
    const totals=new Map(keys.map(k=>[k,Object.fromEntries(fields.map(f=>[f,0]))]));
    const seen=new Set();
    for(const op of operations) {
        const {feature,operation,route,reason,subject,count,failures,nanos}=op;
        assert.ok(totals.has(feature)&&Object.hasOwn(routes,route));
        assert.ok(typeof operation==='string'&&operation.length>0);
        assert.equal(typeof reason,'string');
        assert.equal(typeof subject,'string');
        assert.ok(natural(count)&&count>0&&natural(failures)&&failures<=count&&natural(nanos));
        const key=JSON.stringify([feature,operation,route,reason,subject]);
        assert.ok(!seen.has(key),'Duplicate operation '+key);
        seen.add(key);
        const sum=totals.get(feature);
        sum[routes[route]]+=count;
        sum.failures+=failures;
        if(route==='HANDOFF')sum.handoffNanos+=nanos;
        else assert.equal(nanos,0);
    }
    for(const f of features)for(const key of fields)assert.equal(f[key],totals.get(f.feature)[key],f.feature+'.'+key);
    return {head,features,operations};
}

const cells=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
function build([x,z],mode) {
    const p=(dx,y,dz)=>[x+dx,y,z+dz].join(' ');
    const commands=['fill '+p(0,78,0)+' '+p(15,78,15)+' stone',
        ...[2,5,8,11].map(d=>'summon cow '+[x+d+.5,79,z+4.5].join(' ')+
            ' {NoAI:1b,Silent:'+(d===11?'1b':'0b')+',Tags:["rf_steps"],PersistenceRequired:1b}'),
        'setblock '+p(11,79,10)+' furnace{CookTimeTotal:200,Items:[{Slot:0b,id:"minecraft:iron_ore",Count:1b},{Slot:1b,id:"minecraft:coal",Count:1b}]}',
        'setblock '+p(13,79,10)+' campfire[lit=true]{CookingTimes:[I;1,0,0,0],CookingTotalTimes:[I;600,0,0,0],Items:[{Slot:0b,id:"minecraft:beef",Count:1b}]}'];
    if(mode==='create'||mode==='clocks')commands.push('setblock '+p(11,79,13)+' farmersdelight:stove[lit=true]',
        'setblock '+p(11,80,13)+' farmersdelight:cooking_pot{Inventory:{Size:9,Items:[{Slot:0,id:"farmersdelight:rice",Count:1b},{Slot:7,id:"minecraft:bowl",Count:1b}]}}');
    return commands;
}
const fill=([x,z],y,block)=>'fill '+[x+2,y,z+8,x+9,y,z+11].join(' ')+' '+block;
function worked([x,z],i,mode) {
    const p=(dx,y,dz)=>[x+dx,y,z+dz].join(' ');
    const checks=['if data block '+p(11,79,10)+' Items[{Slot:2b,id:"minecraft:iron_ingot",Count:1b}]',
        'if data block '+p(2,80,8)+' Items[{id:"minecraft:gold_nugget",Count:3b}]',
        'if data block '+p(9,80,11)+' Items[{id:"minecraft:gold_nugget",Count:3b}]'];
    if(mode==='create'||mode==='clocks')checks.push('if data block '+p(11,80,13)+' Inventory.Items[{id:"farmersdelight:cooked_rice"}]');
    return 'execute '+checks.join(' ')+' run say RF_ACTIVITY_DONE_'+i;
}

function verify(snapshot,mode,steps) {
    const {head,features,operations}=snapshot;
    assert.ok(head.startedMs>0&&head.elapsedMs>0&&head.entries>0);
    assert.equal(head.dropped,0);
    assert.ok(features.every(f=>f.failures===0));
    assert.ok(features.every(f=>f.unexpected===0),'off-owner activity '+JSON.stringify(operations.filter(o=>o.route==='UNEXPECTED')));
    const feature=name=>features.find(f=>f.feature===name);
    const actors=feature('entities');
    const moves=operations.filter(o=>o.feature==='hoppers'&&o.operation==='move');
    // Each of 128 chains has one initial pull, two push/pull ticks, and the final push.
    assert.equal(moves.reduce((sum,row)=>sum+row.count,0),128*4);
    if(mode==='auto')assert.ok(moves.some(o=>o.route==='REGION'));
    else {
        assert.ok(moves.every(o=>o.route==='OWNER'&&o.reason==='forge-inventory-owner'));
        for(const key of ['machines','hoppers']) {
            assert.equal(feature(key).eligibleNow,false);
            assert.equal(feature(key).region,0);
            assert.ok(feature(key).owner>0);
        }
    }
    const clockKeys=['furnaces','campfires'];
    for(const key of clockKeys) {
        const on=['auto','probe','clocks'].includes(mode);
        assert.equal(feature(key).eligibleNow,on,key);
        assert.equal(feature(key).clockApplied>0,on,key);
    }
    if(mode==='guard'||mode==='create'||mode==='clocks') {
        assert.deepEqual(features.filter(f=>f.eligibleNow).map(f=>f.feature),mode==='clocks'?clockKeys:[]);
        assert.ok(actors.owner>0);
        assert.equal(actors.region+actors.handoff,0);
        assert.ok(feature('hoppers').owner+feature('machines').owner>0);
    }
    if(mode==='auto'||mode==='probe') {
        assert.ok(feature('dimensions').dimension>0);
        assert.ok(actors.region>0);
    }
    if(mode==='probe') {
        assert.equal(steps.workerSteps,16);
        assert.ok(head.pages>1&&actors.handoff>0&&actors.handoffNanos>0);
        const hops=operations.filter(o=>o.route==='HANDOFF'&&o.feature==='entities');
        for(const name of ['EQUIPMENT','BREATHING','STEP_EFFECT','GAME_EVENT'])
            assert.ok(hops.some(o=>o.operation===name&&o.nanos>0),name);
    }
    if(mode==='guard')assert.equal(steps.workerSteps,0);
    if(mode==='create'||mode==='clocks')
        assert.ok(operations.some(o=>o.route==='OWNER'&&o.subject==='farmersdelight:cooking_pot'));
}

async function run(folder,prefix,mode) {
    const fixture={auto:'v2-main',probe:'v2-probe',guard:'v2-api',create:'v2-create',clocks:'v2-create'};
    assert.ok(Object.hasOwn(fixture,mode)&&/^[a-z0-9-]{1,30}$/.test(prefix));
    const root=fs.realpathSync(folder);
    preflight(root);
    const core='regionforge-1.20.1-0.5.9.jar',probe='regionforgeprobe.jar';
    const installed=checkFixture(root,fixture[mode],core,probe);
    const withProbe=mode==='probe'||mode==='guard';
    for(const jar of withProbe?[core,probe]:[core]) {
        const bytes=fs.readFileSync(new URL('../../build/'+jar,import.meta.url));
        assert.equal(installed[jar],crypto.createHash('sha256').update(bytes).digest('hex'),jar);
    }
    const exercise=async({batch,until})=>{
        const initial=await readFrozen(batch);
        assert.equal(initial.head.entries+initial.head.elapsedMs+initial.head.startedMs+initial.head.dropped,0);
        const overflow=async action=>{
            const out=await batch(command+' '+action+' 2147483647');
            assert.match(out,/page out of range/i);
            assert.equal(parse(out).length,0);
        };
        await overflow('json');
        const active=async()=>page(await batch(command+' json'),1,true).head;
        await batch(command+' start');
        const first=await active();
        assert.ok(first.startedMs>0);
        await batch(command+' clear');
        const cleared=await active();
        assert.ok(cleared.startedMs>first.startedMs);
        await batch(['regionforge safe',...cells.map(([x,z])=>'forceload add '+x+' '+z)]);
        await until(cells.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_ACTIVITY_READY_'+i),
            s=>cells.every((_,i)=>s.includes('[Server] RF_ACTIVITY_READY_'+i)));
        for(const cell of cells) {
            const spawned=await batch(build(cell,mode));
            assert.equal((spawned.match(/Summoned new /g)||[]).length,4);
        }
        await batch([command+' start','regionforge auto']);
        const window=await active();
        assert.ok(window.startedMs>cleared.startedMs);
        // Build all 128 vanilla hopper tickers last, keeping their insertion order contiguous.
        await batch([...cells.map(c=>fill(c,80,'barrel')),
            ...cells.map(c=>fill(c,82,'barrel{Items:[{Slot:0b,id:"minecraft:gold_nugget",Count:3b}]}')),
            ...cells.map(c=>fill(c,81,'hopper[facing=down]'))]);
        let steps=null;
        if(withProbe) {
            await batch('rfsteps start');
            steps=nums(await until('rfsteps report',s=>s.includes('RF_STEP_RESULT completed=16 ')));
            assert.equal(steps.stepErrors,0);
        }
        await until(cells.map((c,i)=>worked(c,i,mode)),s=>cells.every((_,i)=>s.includes('[Server] RF_ACTIVITY_DONE_'+i)));
        await batch(command+' stop');
        const frozen=await readFrozen(batch);
        assert.equal(frozen.head.startedMs,window.startedMs);
        verify(frozen,mode,steps);
        // Observations cover the entire server. Only the current gate context follows the source.
        const nether='minecraft:the_nether';
        const other=page(await batch('execute in '+nether+' run '+command+' json 1'),1,false,nether);
        assert.deepEqual(other.head,{...frozen.head,gateDimension:nether});
        assert.deepEqual(other.operations,frozen.operations.slice(0,8));
        for(const [suffix,n] of [['',1],[' show',1],[' show '+frozen.head.pages,frozen.head.pages]]) {
            const out=await batch(command+suffix);
            assert.ok(out.includes('compat activity recording=false'));
            assert.ok(out.includes('page='+n+'/'+frozen.head.pages));
            assert.equal((out.match(/ eligibleNow=/g)||[]).length,n===1?8:0);
            for(const op of frozen.operations.slice((n-1)*8,n*8))
                assert.ok(out.includes(op.feature+' '+op.operation+' '+op.route+' reason='+op.reason));
        }
        await overflow('show');
        await overflow('json');
        await batch(command+' stop');
        assert.deepEqual(await readFrozen(batch),frozen,'stopped snapshot changed while the world ticked');
        await batch(command+' clear');
        const reset=await readFrozen(batch);
        assert.deepEqual(reset.head,initial.head);
        assert.equal(reset.operations.length,0);
        const final=nums(await batch('regionforge status'));
        assert.equal(final.errors,0);
        console.log('Frozen activity',mode,JSON.stringify(frozen.head));
        return {...frozen,steps};
    };
    const props=path.join(root,'server.properties'),st=fs.lstatSync(props);
    assert.ok(st.isFile()&&st.nlink===1);
    const original=fs.readFileSync(props);
    if(mode==='clocks') {
        // Test only the exact locked Create pack, including its embedded mod IDs.
        const ids='balm,clumps,create,farmersdelight,ferritecore,flywheel,jade,kuma_api,mixinextras,modernfix,ponder,waystones';
        replaceTestPolicy(root,['workers=4','compatibility-profile=strict','trusted-mods=',
            'reviewed-mods.furnaces='+ids,'reviewed-mods.campfires='+ids]);
    }
    try {
        const {session,save,results}=lab(root,prefix,mode,'activity');
        assert.deepEqual(results.sha256,installed);
        await session(exercise);
        assert.deepEqual(checkFixture(root,fixture[mode],core,probe),installed);
        save();
    } finally {
        if(mode==='clocks')restoreTestPolicy(root);
        fs.writeFileSync(props,original);
    }
}

if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)) {
    const args=process.argv.slice(2);
    assert.equal(args.length,3,'Expected <fixture> <prefix> auto|probe|guard|create|clocks');
    await run(...args);
}

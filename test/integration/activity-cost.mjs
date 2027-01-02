// Short paired observations on a marked test server. No player-capacity or speed thresholds.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {lab,nums} from './lab.mjs';
import {preflight} from './test-policy.mjs';
import {checkFixture} from './forge-matrix.mjs';
import {readFrozen} from './compat-activity.mjs';
import {verifySpan} from './tick-health.mjs';

const [dir,profile,mode,...extra]=process.argv.slice(2);
assert.ok(dir&&!extra.length&&/^[a-z0-9-]{1,30}$/.test(profile||'')&&['auto','probe'].includes(mode),
    'node test/integration/activity-cost.mjs <marked fixture> <fresh profile> auto|probe');
const root=fs.realpathSync(dir),core='regionforge-1.20.1-0.5.9.jar',probe='regionforgeprobe.jar';
preflight(root);
const names=mode==='auto'?[core]:[core,probe];
const hashes=Object.fromEntries(names.map(name=>[name,crypto.createHash('sha256')
    .update(fs.readFileSync(new URL('../../build/'+name,import.meta.url))).digest('hex')]));
const fixture=mode==='auto'?'v2-main':'v2-probe';
assert.deepEqual(checkFixture(root,fixture,core,probe),hashes);
const props=path.join(root,'server.properties'),st=fs.lstatSync(props);
assert.ok(st.isFile()&&st.nlink===1);
const original=fs.readFileSync(props);
const cells=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
const command='regionforge compat activity';
const order=[false,true,true,false,true,false,false,true];

async function exercise({batch,until,delay}) {
    await batch(cells.map(([x,z])=>'forceload add '+x+' '+z));
    await until(cells.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_COST_READY_'+i),
        out=>cells.every((_,i)=>out.includes('[Server] RF_COST_READY_'+i)));
    const setup=[];
    for(const [x,z] of cells) {
        setup.push('fill '+[x,78,z,x+15,78,z+15].join(' ')+' stone',
            'fill '+[x,79,z+8,x+15,79,z+11].join(' ')+' hopper[facing=down]');
        for(let i=0;i<32;i++)setup.push('summon cow '+[x+1.5+i%8*1.6,79,z+1.5+Math.floor(i/8)*1.6].join(' ')+
            ' {NoAI:1b,Silent:1b,PersistenceRequired:1b,Tags:["rf_cost"]}');
    }
    assert.equal(((await batch(setup)).match(/Summoned new /g)||[]).length,128);
    // Warm the enabled path as well. Stop and paginate only outside measured intervals.
    await batch(command+' start');
    await delay(6000);
    await batch(command+' stop');
    const windows=[];
    for(const active of order) {
        await batch(command+(active?' start':' clear'));
        const before=nums(await batch('regionforge status'));
        const cursor=nums(await batch('regionforge health mark')).cursor;
        assert.ok(Number.isSafeInteger(cursor)&&cursor>0);
        await delay(6000);
        const span=verifySpan(nums(await batch('regionforge health since '+cursor)));
        assert.equal(span.window,span.cursor-cursor);
        const after=nums(await batch('regionforge status'));
        assert.equal(after.errors,0);
        const animalTicks=after.animalTicks-before.animalTicks;
        assert.ok(animalTicks>0);
        await batch(command+' stop');
        const {head,features}=await readFrozen(batch);
        assert.equal(head.dropped,0);
        assert.ok(features.every(f=>!f.failures&&!f.unexpected));
        const entities=features.find(f=>f.feature==='entities');
        const hoppers=features.find(f=>f.feature==='hoppers');
        if(active) {
            assert.ok(entities.region>=animalTicks);
            assert.ok(hoppers.region+hoppers.owner>0);
            if(mode==='probe')assert.ok(entities.handoff>0);
        } else assert.equal(head.entries+head.startedMs,0);
        const row={active,animalTicks,span,entries:head.entries,entities,hoppers};
        windows.push(row);
        console.log(mode,active?'on':'off',span.samples,span.workMs,span.workP95,span.tps);
    }
    assert.match(await batch('execute if entity @e[tag=rf_cost]'),/128/);
    return {windows};
}

try {
    const {session,save,results}=lab(root,profile,mode,'activitycost');
    assert.deepEqual(results.sha256,hashes);
    await session(exercise);
    assert.deepEqual(checkFixture(root,fixture,core,probe),hashes);
    save();
} finally {
    fs.writeFileSync(props,original);
}

// Separate experiment on the three locked server-side mods. Never trust or
// configure a mod from a report, or modify the profile under test.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {checkFixture} from './forge-matrix.mjs';
import {core,verifyPolicy} from './forge-logistics.mjs';
import {preflight} from './test-policy.mjs';

const ids=['clumps','ferritecore','mixinextras','modernfix'];

export function strictArguments([directory,label,kind,...extra]){
    assert.ok(directory&&label&&!extra.length&&['normal4','normal6'].includes(kind),
        'strict-crowd.mjs <utility-strict fixture> <forge40-4-name or forge40-6-name> normal4|normal6');
    assert.match(label,/^forge40-[46]-[a-z0-9][a-z0-9-]{0,13}$/);
    assert.equal(label[8],kind.at(-1));
    return [directory,label,'auto','prepare','40','60','soak',kind];
}

export function strictPack(root){
    preflight(root);
    const config=path.join(root,'config','regionforge.properties');
    const st=fs.lstatSync(config);
    assert.ok(st.isFile()&&st.nlink===1);
    assert.equal(fs.readFileSync(config,'utf8').replaceAll('\r\n','\n'),
        'workers=4\ntrusted-mods=\ncompatibility-profile=strict\n');
    const sha256=checkFixture(root,'v2-strict',core,'regionforgeprobe.jar');
    const current=fs.readFileSync(new URL('../../build/'+core,import.meta.url));
    assert.equal(sha256[core],createHash('sha256').update(current).digest('hex'));
    return {core,sha256};
}

export function readStrictGates(output){
    const [head,...rows]=output.split(/\r?\n/).filter(s=>s.includes('{"type":"compat'))
        .map(s=>JSON.parse(s.slice(s.indexOf('{"type":"compat'))));
    assert.equal(head?.type,'compat');
    assert.deepEqual([head.schema,head.mode,head.profile,head.dimension],[1,'auto','strict','minecraft:overworld']);
    assert.deepEqual([head.entries,head.page,head.pages,head.nextPage,head.conflicts],[ids.length,1,1,0,0]);
    assert.deepEqual([head.dimensionGuard,head.liveGuard,head.vanillaEligibleAtStartup],
        ['unreviewed-mods','unreviewed-mods',false]);
    const features=rows.filter(r=>r.type==='compat_feature'),mods=rows.filter(r=>r.type==='compat_mod');
    assert.equal(features.length+mods.length,rows.length);
    verifyPolicy(features,ids.length,'strict');
    for(const f of features)assert.deepEqual(f.blockedBy,ids);
    assert.deepEqual(mods.map(m=>m.id),ids);
    for(const m of mods){
        assert.equal(m.legacyTrusted,false);
        assert.deepEqual(m.reviewed,[]);
        assert.deepEqual(m.blocked,features.map(f=>f.feature));
    }
    return {head,features,mods};
}

export function checkStrictSample(row){
    assert.equal(row.workers,4);
    const sample={workers:row.workers};
    // Generic region preparation may still run. Check the protected callbacks.
    for(const key of ['worldBatches','entityBatches','entityPeak','callbackBatches','randomBatches',
        'hopperBatches','hopperPeak','hopperTransfers','hopperTicks','hopperOwnerCalls','hopperBuffered',
        'machineBatches','machineTicks','joinedMachineTicks','cookWindows','campfireSteps','errors']){
        assert.equal(row[key],0,key);
        sample[key]=row[key];
    }
    return sample;
}

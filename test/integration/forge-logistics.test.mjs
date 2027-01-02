// Offline negative cases. No real servers, network or game files required.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {cells,cargo,verifySlots,verifyPolicy,compare,core} from './forge-logistics.mjs';
import {expectedMods} from './forge-matrix.mjs';

test('four independent boundaries preserve two tagged rice stacks and one paper stack',()=>{
    assert.equal(cells.length,4);
    for(const c of cells) {
        assert.equal((c.basket[0]>>4)-(c.feed[0]>>4),1);
        const expected=cargo(c.id);
        assert.equal(expected.reduce((n,s)=>n+s.Count,0),9);
        assert.equal(expected[0].id,expected[1].id);
        assert.notDeepEqual(expected[0].tag,expected[1].tag);
        verifySlots([...expected].reverse(),expected);
        for(const change of [
            items=>items.pop(),
            items=>items[0].Count++,
            items=>items[1].Slot=0,
            items=>delete items[0].tag,
            items=>items[0].tag=items[1].tag,
            items=>items[0].tag.route.lane++,
            items=>items[0].tag.route.steps.reverse()
        ]) {
            const items=structuredClone(expected);
            change(items);
            assert.throws(()=>verifySlots(items,expected));
        }
    }
});

test('a scoped run may clear just machines and hoppers',()=>{
    const keys=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires'];
    const rows=keys.map(feature=>({feature,state:'blocked',reviewClear:false,blockedCount:9,reasons:['mod-review']}));
    verifyPolicy(rows,9,'strict');
    assert.throws(()=>verifyPolicy(rows,9,'scoped'));
    for(const i of [4,5])Object.assign(rows[i],{reviewClear:true,blockedCount:0,
        reasons:[i===4?'forge-ticker-owner':'forge-inventory-owner']});
    verifyPolicy(rows,9,'scoped');
    for (const i of [4,5]) {
        const unsafe=structuredClone(rows);
        unsafe[i].state='eligible';
        assert.throws(()=>verifyPolicy(unsafe,9,'scoped'));
    }
    assert.throws(()=>verifyPolicy(rows,9,'strict'));
    rows[0].blockedCount--;
    assert.throws(()=>verifyPolicy(rows,9,'scoped'));
});

test('A/B comparison requires identical locked packs, both saved phases and matching inventories',()=>{
    const sha256=Object.fromEntries(expectedMods('v2-mods').map(m=>[m.filename,'a'.repeat(64)]));
    const base={pack:'mods',mode:'baseline',sha256,runs:['jammed','drained'].map((stage,i)=>({
        audit:{stage,chunks:8,containers:132,inventorySha256:String(i).repeat(64)},policy:null,counters:null}))};
    const guarded=structuredClone(base);
    guarded.mode='strict';
    guarded.sha256[core]='b'.repeat(64);
    for(const run of guarded.runs){
        run.policy=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires']
            .map(feature=>({feature,state:'blocked',reviewClear:false,blockedCount:9,reasons:['mod-review']}));
        run.counters={hopperTransfers:0,joinedMachineTicks:0};
    }
    compare(base,guarded);
    for(const change of [
        r=>r.runs.pop(),
        r=>r.runs[0].audit.inventorySha256='e'.repeat(64),
        r=>r.runs.reverse(),
        r=>r.pack='create',
        r=>r.mode='baseline',
        r=>r.mode='scoped',
        r=>r.runs[1].counters.hopperTransfers++,
        r=>r.runs[0].counters.joinedMachineTicks++,
        r=>r.runs[0].policy.pop(),
        r=>delete r.sha256[core],
        r=>r.sha256[Object.keys(sha256)[0]]='f'.repeat(64),
        r=>r.sha256.extra='c'.repeat(64)
    ]) {
        const suspect=structuredClone(guarded);
        change(suspect);
        assert.throws(()=>compare(base,suspect));
    }
    for(const r of [base,guarded])r.runs[0].audit.containers=0;
    assert.throws(()=>compare(base,guarded));
});

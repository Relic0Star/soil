// In-memory tests for stopped-save validation. No game, fixture or network required.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {lanes,shipment,auditVault,compare} from './create-inventory.mjs';
import {core} from './forge-logistics.mjs';
import {expectedMods} from './forge-matrix.mjs';

function model(locked=true) {
    const blocks=[],drops=[];
    for(const c of lanes) {
        const add=(p,id,data)=>blocks.push({x:p[0],y:p[1],z:p[2],id,...data});
        add(c.from,'minecraft:barrel',{Items:[]});
        add(c.feed,'minecraft:hopper',{Items:[]});
        add(c.vault,'create:item_vault',{Size:1,Length:1,Inventory:{Size:20,Items:locked?shipment(c.id):[]}});
        add(c.drain,'minecraft:hopper',{Items:[]});
        add(c.to,'minecraft:barrel',{Items:locked?[]:shipment(c.id)});
    }
    return {blocks,drops,read:(dim,type,xPos,zPos)=>({xPos,zPos,
        block_entities:blocks.filter(b=>b.x>>4===xPos&&b.z>>4===zPos)}),
        entityChunks:()=>[{Entities:drops}]};
}

test('four lanes cross the chunk boundary in both directions',()=>{
    assert.equal(lanes.length,4);
    for(const lane of lanes) {
        assert.equal((lane.feed[0]>>4)+1,lane.vault[0]>>4);
        assert.equal((lane.to[0]>>4)+1,lane.drain[0]>>4);
        const cargo=shipment(lane.id);
        assert.equal(cargo.length,4);
        assert.equal(cargo[0].id,'create:brass_ingot');
        assert.equal(cargo[1].id,cargo[0].id);
        assert.notDeepEqual(cargo[0].tag,cargo[1].tag);
        assert.equal(cargo[2].id,'create:andesite_alloy');
        assert.ok(!cargo[3].tag);
    }
    const first=auditVault(model(),'locked'),second=auditVault(model(false),'delivered');
    for(const r of [first,second]) {
        assert.equal(r.chunks,8);
        assert.equal(r.containers,20);
        assert.equal(r.items,44);
    }
    assert.notEqual(first.inventorySha256,second.inventorySha256);
    const reordered=model();
    reordered.blocks[2].Inventory.Items.reverse();
    assert.deepEqual(auditVault(reordered,'locked'),first);
});

test('reject lost, duplicated, swapped and dropped cargo or a malformed vault',()=>{
    for(const change of [
        s=>s.blocks.pop(),
        s=>s.blocks.push(s.blocks[0]),
        s=>s.blocks[2].id='minecraft:barrel',
        s=>s.blocks[2].Length=2,
        s=>s.blocks[2].Inventory.Size=21,
        s=>s.blocks[2].Inventory.Items.pop(),
        s=>s.blocks[2].Inventory.Items[1].Slot=0,
        s=>s.blocks[2].Inventory.Items[0].Count++,
        s=>s.blocks[2].Inventory.Items[0].tag=s.blocks[2].Inventory.Items[1].tag,
        s=>s.blocks[2].Inventory.Items=shipment(1),
        s=>s.blocks[4].Items=shipment(0),
        s=>s.drops.push({id:'minecraft:item',Item:shipment(2)[3]})
    ]) {
        const s=model();
        change(s);
        assert.throws(()=>auditVault(s,'locked'));
    }
    assert.throws(()=>auditVault(model(),'delivered'));
});

test('A/B comparison binds modes, exact pack and both phase proofs',()=>{
    const sha256=Object.fromEntries(expectedMods('v2-create').map(m=>[m.filename,'a'.repeat(64)]));
    const base={mode:'baseline',sha256,runs:['locked','delivered'].map((stage,i)=>({
        audit:auditVault(model(!i),stage),policy:null,counters:null}))};
    const strict=structuredClone(base);
    strict.mode='strict';
    strict.sha256[core]='b'.repeat(64);
    for(const run of strict.runs) {
        run.policy=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires']
            .map(feature=>({feature,state:'blocked',reviewClear:false,blockedCount:12,reasons:['mod-review']}));
        run.counters={errors:0,hopperTransfers:0,joinedMachineTicks:0};
    }
    compare(base,strict);
    for(const change of [
        r=>r.runs.reverse(),
        r=>r.runs.pop(),
        r=>r.runs[1].audit.items++,
        r=>r.runs[0].audit.inventorySha256='0'.repeat(64),
        r=>r.runs[0].counters.hopperTransfers++,
        r=>r.mode='scoped',
        r=>delete r.sha256[core],
        r=>r.sha256[Object.keys(sha256)[0]]='e'.repeat(64)
    ]) {
        const copy=structuredClone(strict);
        change(copy);
        assert.throws(()=>compare(base,copy));
    }
});

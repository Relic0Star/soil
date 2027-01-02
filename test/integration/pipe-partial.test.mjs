// Offline stopped-save and A/B checks. No Minecraft process or test fixture required.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {cells,core} from './forge-logistics.mjs';
import {inventoryJars} from './inventory-pack.mjs';
import {auditPartial,compare} from './pipe-partial.mjs';

function model(delivered=false){
    const chunks=new Map(),drops=[],lines=[];
    for(const {id,x,z} of cells){
        const stack=(Slot,serial,Count)=>({Slot,Count,id:serial===2?'minecraft:paper':'farmersdelight:rice',
            tag:{route:{lane:id,serial:'shipment-'+serial,steps:[id,17,-3]},batch:'soil'}});
        const barrel=(dx,Items)=>({x:x+dx,y:81,z:z+4,id:'minecraft:barrel',Items});
        const rest=[stack(0,0,2),stack(1,1,3),stack(2,2,2)];
        const source=barrel(15,delivered?[]:rest);
        const receiver=barrel(17,[stack(0,0,64),...(delivered?[stack(1,0,2),stack(2,1,3),stack(3,2,2)]:
            Array.from({length:26},(_,i)=>({Slot:i+1,id:'minecraft:cobblestone',Count:64})))]);
        const pipe={x:x+16,y:81,z:z+4,id:'pipez:item_pipe',ExtractingSides:[0,0,0,0,1,0],
            DisconnectedSides:[0,0,0,0,0,0],Upgrades:[]};
        const state={Name:pipe.id,Properties:{has_data:'true',west:'true',east:'true'}};
        // At local (0,1,4), the first nibble of word 20 selects the pipe.
        const data=Array.from({length:256},()=>[0,0]);
        data[20]=[0,1];
        for(const [offset,blocks] of [[0,[source]],[1,[pipe,receiver]]]){
            const xPos=(x>>4)+offset,zPos=z>>4;
            const palette=[{Name:'minecraft:barrel'},state];
            chunks.set([xPos,zPos].join(','),{xPos,zPos,Status:'minecraft:full',block_entities:blocks,
                sections:[{Y:5,block_states:offset?{palette,data}:{palette:palette.slice(0,1)}}]});
        }
        lines.push({source,receiver,pipe,state});
    }
    return {lines,chunks,drops,read:(dim,type,x,z)=>chunks.get([x,z].join(',')),entityChunks:()=>[{Entities:drops}]};
}

test('partial save credits only the two accepted items per line, then all 36 after restart',()=>{
    for(const [stage,queued,delivered,filler] of [['partial',28,8,6656],['delivered',0,36,0]]){
        const save=model(!queued),audit=auditPartial(save,stage);
        assert.equal(audit.stage,stage);
        assert.equal(audit.chunks,8);
        assert.equal(audit.inventories.length,4);
        assert.deepEqual([audit.seeded,audit.queued,audit.delivered,audit.filler,audit.drops],[248,queued,delivered,filler,0]);
        save.lines[0].receiver.Items.reverse();
        assert.deepEqual(auditPartial(save,stage),audit);
        assert.throws(()=>auditPartial(save,queued?'delivered':'partial'));
    }
});

test('preserve the actual delivery slots even when Pipez visits another source stack first',()=>{
    const save=model(true),items=save.lines[0].receiver.Items;
    [items[1].Slot,items[2].Slot]=[2,1];
    const {receiver}=auditPartial(save,'delivered').inventories[0];
    assert.deepEqual(receiver.map(s=>[s.Slot,s.tag.route.serial]),[
        [0,'shipment-0'],[1,'shipment-1'],[2,'shipment-0'],[3,'shipment-2']]);
});

test('reject incorrect remainders, changed tags, filler loss, duplicates, broken connections and drops',()=>{
    for(const change of [
        s=>s.lines[0].source.Items[0].Count++,
        s=>s.lines[1].source.Items[1].tag.route.serial='shipment-0',
        s=>s.lines[2].receiver.Items[0].tag.route.steps[1]--,
        s=>s.lines[3].receiver.Items[0].Count--,
        s=>s.lines[3].receiver.Items[26].Count--,
        s=>s.lines[0].receiver.Items[26].Slot=25,
        s=>s.lines[2].source.Items.push(s.lines[2].source.Items[0]),
        s=>s.lines[1].pipe.ExtractingSides.reverse(),
        s=>s.lines[0].pipe.DisconnectedSides[5]=1,
        s=>s.lines[2].pipe.Upgrades.push({}),
        s=>s.lines[0].state.Properties.east='false',
        s=>s.lines[3].state.Name='minecraft:barrel',
        s=>s.chunks.values().next().value.block_entities.push(s.lines[0].source),
        s=>s.drops.push({id:'minecraft:item',Item:{id:'minecraft:paper'}}),
        s=>s.drops.push({id:'minecraft:item',Item:{id:'other:item',tag:{route:{}}}})
    ]){
        const save=model();
        change(save);
        assert.throws(()=>auditPartial(save,'partial'));
    }
    for(const change of [
        s=>s.lines[0].source.Items.push(s.lines[0].receiver.Items[1]),
        s=>s.lines[1].receiver.Items[3].Slot=2,
        s=>s.lines[2].receiver.Items[2].tag.route.lane=1,
        s=>s.lines[3].receiver.Items[0].Count--,
        s=>s.lines[3].receiver.Items[1].Slot=27,
        s=>s.drops.push({id:'minecraft:item',Item:{id:'farmersdelight:rice'}})
    ]){
        const save=model(true);
        change(save);
        assert.throws(()=>auditPartial(save,'delivered'));
    }
});

test('comparison independently checks both ledgers, the locked pack, both holds and strict guards',()=>{
    const sha256=Object.fromEntries(inventoryJars.map(name=>[name,'a'.repeat(64)]));
    const base={mode:'baseline',sha256,runs:['partial','delivered'].map((stage,n)=>({
        reopened:!!n,blockedTicks:40,reloadedChunks:n?0:8,policy:null,blockedMods:[],audit:auditPartial(model(!!n),stage)
    }))};
    const strict=structuredClone(base);
    strict.mode='strict';
    strict.sha256[core]='b'.repeat(64);
    strict.sha256['regionforgeprobe.jar']='c'.repeat(64);
    const blockedMods=['ae2','balm','clumps','create','farmersdelight','ferritecore','flywheel','guideme','jade',
        'kuma_api','mekanism','mixinextras','modernfix','pipez','ponder','refinedstorage','regionforgeprobe',
        'sophisticatedbackpacks','sophisticatedcore','sophisticatedstorage','waystones'];
    const policy=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires'].map(feature=>({
        feature,state:'blocked',reviewClear:false,reasons:['mod-review'],blockedCount:blockedMods.length,blockedBy:blockedMods.slice(0,12)}));
    for(const run of strict.runs)Object.assign(run,{policy,blockedMods,errors:0,hopperTransfers:0,joinedMachineTicks:0});
    compare(base,strict);
    for(const change of [
        r=>r.runs.reverse(),r=>r.runs.pop(),r=>r.runs[0].blockedTicks=39,r=>r.runs[1].blockedTicks=0,
        r=>r.runs[0].reloadedChunks--,r=>r.runs[1].reopened=false,r=>r.runs[0].errors++,
        r=>r.runs[0].policy[4].reviewClear=true,r=>r.runs[1].blockedMods.pop(),
        r=>r.runs[1].hopperTransfers++,r=>r.runs[0].joinedMachineTicks++,
        r=>delete r.sha256[core],r=>delete r.sha256['regionforgeprobe.jar'],r=>r.sha256[inventoryJars[0]]='e'.repeat(64)
    ]){
        const copy=structuredClone(strict);
        change(copy);
        assert.throws(()=>compare(base,copy));
    }
    for(const change of [
        r=>r.runs[0].audit.delivered++,r=>r.runs[1].audit.seeded--,r=>r.runs[1].audit.drops++,
        r=>r.runs[0].audit.inventories[1].source[0].Count++,
        r=>r.runs[0].audit.inventories[1].receiver.pop(),
        r=>r.runs[1].audit.inventories[0].receiver[2].tag.route.serial='shipment-0',
        r=>r.runs[1].audit.inventories.pop(),r=>delete r.sha256[inventoryJars[0]]
    ]){
        const pair=structuredClone([base,strict]);
        pair.forEach(change);
        assert.throws(()=>compare(...pair));
    }
});

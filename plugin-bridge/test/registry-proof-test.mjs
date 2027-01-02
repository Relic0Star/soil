import assert from 'node:assert/strict';
import {verifyRegistry,verifyPlayerSaves,expectedRegistry,storedItems,verifySealedLoot,verifyEditedContainers,expectedEdit} from './registry-proof.mjs';

let rejected=0;
{
    const first={returning:false,savedPlayerSha256:'a'.repeat(64)};
    const restart={returning:true,loadedPlayerSha256:first.savedPlayerSha256,savedPlayerSha256:'b'.repeat(64)};
    verifyPlayerSaves(first,restart);
    verifyPlayerSaves(first,{...restart,savedPlayerSha256:first.savedPlayerSha256});
    for (const change of [
        a=>a.returning=true, (a,b)=>b.returning=false,
        a=>a.loadedPlayerSha256=null, a=>a.loadedPlayerSha256=a.savedPlayerSha256,
        a=>delete a.savedPlayerSha256, (a,b)=>delete b.loadedPlayerSha256, (a,b)=>delete b.savedPlayerSha256,
        (a,b)=>b.loadedPlayerSha256=b.savedPlayerSha256,
        (a,b)=>a.savedPlayerSha256=b.loadedPlayerSha256='A'.repeat(64),
        (a,b)=>a.savedPlayerSha256=b.loadedPlayerSha256='a'.repeat(63),
        (a,b)=>b.savedPlayerSha256='g'.repeat(64), (a,b)=>b.savedPlayerSha256='b'.repeat(65),
        (a,b)=>b.savedPlayerSha256=[b.savedPlayerSha256]
    ]) {
        const a={...first},b={...restart};
        change(a,b);
        assert.throws(()=>verifyPlayerSaves(a,b),assert.AssertionError);
        rejected++;
    }
}
for (const returning of [false,true]) {
    const first=returning?'dirt':'stone',last=returning?'stone':'dirt';
    const row={returning,mark:[
        ...(returning?['SOIL_NATIVE_RESTORED']:[]),
        'SOIL_TAG_BEFORE','WITNESS bound registry tag '+first,'SOIL_TAG_AFTER','WITNESS bound registry tag '+last,
        'SOIL_NATIVE_READY','SOIL_ITEM_SETUP','WITNESS native inventory and block preserved','SOIL_NATIVE_SET',
        'WITNESS inventory SoilEdited diamonds=2','SOIL_ITEM_OK','SOIL_NATIVE_OK','SOIL_NATIVE_PLACE','saved native slots and capability'
    ],nativeItems:[
        {Slot:7,id:'minecraft:brick',Count:6,ForgeCaps:{'soilcheck:probe':{value:913}}},
        {Slot:8,id:'soilcheck:gear',Count:7,tag:{probe:42}},
        {Slot:6,id:'minecraft:feather',Count:4,types:['NaN','-Infinity']}
    ]};
    row.chat=row.mark.filter(s=>s.startsWith('WITNESS')).map(text=>({text}));
    const lines=row.mark.filter(s=>s.startsWith('SOIL_')).flatMap(s=>/^SOIL_NATIVE_(RESTORED|SET|OK)$/.test(s)?
        ['gear','brick','caps','block','feather','ordinary','attached','chest','sealed'].map(key=>s+'_'+key):s==='SOIL_TAG_AFTER'?[s,s]:[s])
        .map(s=>'[Server] '+s);
    const verify=(r=row,l=lines)=>verifyRegistry(r,l.join('\r\n'));
    assert.deepEqual(verify(),expectedRegistry(returning));
    function altered(action) {
        const r=structuredClone(row),output=[...lines];
        action(r,output);
        assert.throws(()=>verify(r,output),assert.AssertionError);
        rejected++;
    }
    for (let i=0;i<row.mark.length;i++) altered(r=>r.mark.splice(i,1));
    for (let i=0;i<row.chat.length;i++) altered(r=>r.chat.splice(i,1));
    for (let i=0;i<lines.length;i++) {
        if (lines[i].endsWith('TAG_AFTER')) continue;
        altered((r,l)=>l.splice(i,1));
    }
    altered(r=>r.returning=!returning);
    altered(r=>r.mark.reverse());
    altered(r=>r.chat[1].text=r.chat[0].text);
    altered((r,l)=>l.reverse());
    altered((r,l)=>l.push(l.at(-2)));
    const persisted=[{Slot:6,id:'minecraft:feather',Count:4,tag:{samples:[3,-Infinity],probe:NaN}},...row.nativeItems.slice(0,2)];
    assert.deepEqual(storedItems(persisted),row.nativeItems);
    for(const mutate of [f=>f.tag.samples[1]=Infinity,f=>f.tag.probe='NaNd',f=>f.tag.probe=null]) {
        const changed=structuredClone(persisted);
        mutate(changed[0]);
        assert.throws(()=>storedItems(changed),assert.AssertionError);
        rejected++;
    }
    altered(r=>r.nativeItems[0].ForgeCaps['soilcheck:probe'].value=17);
    altered(r=>r.nativeItems[2].types.pop());
    altered(r=>delete r.nativeItems[0].ForgeCaps);
    altered(r=>r.nativeItems[0].ForgeCaps['soilcheck:probe'].value++);
    altered(r=>r.nativeItems[1].tag.probe++);
    altered(r=>r.nativeItems[1].id='minecraft:air');
    altered(r=>r.nativeItems[1].Count--);
    altered(r=>r.nativeItems[0].Slot=8);
}
for(const [x,y,z] of [[13,82,3],[9,64,3]]) {
    const barrel={x,y,z,id:'minecraft:barrel',LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:[0,137]};
    const check=block_entities=>verifySealedLoot({block_entities},x,y,z);
    check([barrel]);
    for(const data of [[],[barrel,barrel],[{...barrel,Items:[]}],[{...barrel,LootTableSeed:[0,138]}],
        [{...barrel,LootTable:'minecraft:empty'}],[{...barrel,x:x+1}],[{...barrel,id:'minecraft:chest'}]]) {
        assert.throws(()=>check(data),assert.AssertionError);
        rejected++;
    }
}
// Three blocks lie in distinct packed longs. Require both the real chest and
// its block entity so stale NBT under a replaced block cannot pass.
const palette=[{Name:'minecraft:air'},{Name:'minecraft:chest',Properties:{facing:'north'}},
    {Name:'minecraft:glass'},{Name:'minecraft:barrel',Properties:{facing:'up'}}];
const data=Array.from({length:256},()=>[0,0]);
for(const i of [1,2,3])data[i][0]=i<<4;
const chunk={Status:'minecraft:full',DataVersion:3465,xPos:0,zPos:0,sections:[{Y:4,block_states:{palette,data}}],
    block_entities:[
        {x:9,y:64,z:1,id:'minecraft:chest',Items:[{Slot:4,id:'soilcheck:gear',Count:8,tag:{probe:45}}]},
        {x:9,y:64,z:3,id:'minecraft:barrel',LootTable:'minecraft:chests/simple_dungeon',LootTableSeed:[0,137]}]};
assert.deepEqual(verifyEditedContainers(chunk),expectedEdit);
for(const change of [
    c=>c.Status='minecraft:empty',c=>c.xPos++,c=>c.zPos--,c=>c.DataVersion--,
    c=>c.block_entities.splice(0,1),c=>c.block_entities.push(c.block_entities[0]),
    c=>c.block_entities[0].Items[0].Count--,c=>c.block_entities[0].Items[0].Slot++,
    c=>c.block_entities[0].Items[0].id='minecraft:apple',c=>c.block_entities[0].Items[0].tag.probe--,
    c=>c.block_entities[0].Items.push(c.block_entities[0].Items[0]),c=>c.block_entities[1].Items=[],
    c=>c.sections[0].block_states.palette[1].Properties.facing='east',
    c=>c.sections[0].block_states.palette[3].Properties.facing='down',
    c=>c.sections[0].block_states.data.pop(),c=>c.sections[0].block_states.data[2]=[0,0],
    c=>c.sections[0].block_states.data[1]=[32,0],c=>c.sections[0].block_states.data[3]=[0,0],
]) {
    const copy=structuredClone(chunk);
    change(copy);
    assert.throws(()=>verifyEditedContainers(copy),assert.AssertionError);
    rejected++;
}
console.log('PASS tag transitions, native items, sealed loot, saved WorldEdit selection and capabilities,',rejected,'invalid records rejected');

import assert from 'node:assert/strict';
import {savedBlock} from '../../test/integration/saved-block.mjs';

// Only these aggregate values enter the public report. Do not include player data.
export function expectedRegistry(returning) {
    return {before:returning?'dirt':'stone',after:returning?'stone':'dirt',restored:returning,
        nativeBlock:'soilcheck:probe_block',gear:7,probe:42,bricks:6,capability:913,
        nestedGear:9,nonFinite:true,sealedLoot:true,forgePlacement:'minecraft:granite'};
}

// Compare the two local receipts before discarding player data from the public summary.
export function verifyPlayerSaves(first,restart) {
    assert.equal(first?.returning,false,'expected first bridge run');
    assert.equal(restart?.returning,true,'expected returning bridge run');
    assert.ok(!Object.hasOwn(first,'loadedPlayerSha256'),'first bridge run loaded an existing player save');
    const digest=value=>typeof value==='string' && /^[0-9a-f]{64}$/.test(value);
    assert.ok(digest(first.savedPlayerSha256),'invalid first player save digest');
    assert.ok(digest(restart.loadedPlayerSha256),'invalid loaded player save digest');
    assert.ok(digest(restart.savedPlayerSha256),'invalid returning player save digest');
    assert.ok(first.savedPlayerSha256===restart.loadedPlayerSha256,'restart did not load the first player save');
}

// Read the stopped Anvil data, never an inventory accessor that fills a loot table.
export function verifySealedLoot(chunk,x,y,z) {
    const at=chunk.block_entities.filter(b=>b.x===x && b.y===y && b.z===z);
    assert.equal(at.length,1);
    const [barrel]=at;
    assert.equal(barrel.id,'minecraft:barrel');
    assert.equal(barrel.LootTable,'minecraft:chests/simple_dungeon');
    assert.deepEqual(Array.from(barrel.LootTableSeed??[]),[0,137]);
    assert.equal(barrel.Items,undefined);
}

export const expectedEdit=Object.freeze({chest:'north',slot:4,gear:8,probe:45,neighbor:'minecraft:glass',
    barrel:'up',sealedLoot:true});

export function verifyEditedContainers(chunk) {
    assert.equal(chunk.DataVersion,3465);
    const chest=savedBlock(chunk,9,64,1),neighbor=savedBlock(chunk,9,64,2),barrel=savedBlock(chunk,9,64,3);
    assert.equal(chest.Name,'minecraft:chest');
    assert.equal(barrel.Name,'minecraft:barrel');
    verifySealedLoot(chunk,9,64,3);
    const at=chunk.block_entities.filter(b=>b.x===9&&b.y===64&&b.z===1);
    assert.equal(at.length,1);
    assert.equal(at[0].id,'minecraft:chest');
    assert.equal(at[0].LootTable,undefined);
    assert.ok(Array.isArray(at[0].Items)&&at[0].Items.length===1);
    const [stack]=at[0].Items;
    assert.equal(stack.id,'soilcheck:gear');
    assert.deepEqual(stack.tag,{probe:45});
    const result={chest:chest.Properties?.facing,slot:stack.Slot,gear:stack.Count,probe:stack.tag.probe,
        neighbor:neighbor.Name,barrel:barrel.Properties?.facing,sealedLoot:true};
    assert.deepEqual(result,expectedEdit);
    return result;
}

// JSON would coerce both NaN and infinities to null. Check the actual binary
// NBT values before encoding only their validated types for the local receipt.
export function storedItems(slots) {
    assert.equal(slots.length,3);
    const [feather,brick,gear]=slots;
    assert.deepEqual(feather,{Slot:6,id:'minecraft:feather',Count:4,tag:{samples:[3,-Infinity],probe:NaN}});
    return [brick,gear,{Slot:6,id:feather.id,Count:feather.Count,types:['NaN','-Infinity']}];
}

export function verifyRegistry(row,log) {
    const {returning,mark,chat,nativeItems}=row;
    assert.equal(typeof returning,'boolean');
    const {before,after}=expectedRegistry(returning);
    const tag='WITNESS bound registry tag ';
    const native='WITNESS native inventory and block preserved';
    const inventory='WITNESS inventory SoilEdited diamonds=2';
    const stages=[...(returning?['SOIL_NATIVE_RESTORED']:[]),'SOIL_TAG_BEFORE',tag+before,
        'SOIL_TAG_AFTER',tag+after,'SOIL_NATIVE_READY','SOIL_ITEM_SETUP',native,'SOIL_NATIVE_SET',inventory,
        'SOIL_ITEM_OK','SOIL_NATIVE_OK','SOIL_NATIVE_PLACE','saved native slots and capability'];
    assert.deepEqual(mark.filter(s=>/^(SOIL_(NATIVE_|TAG_|ITEM_)|WITNESS bound registry tag |WITNESS native inventory|WITNESS inventory |saved native slots)/.test(s)),stages);
    assert.deepEqual(chat.map(p=>p.text).filter(s=>s.startsWith(tag)||s===native||s===inventory),
        [tag+before,tag+after,native,inventory]);
    const tokens=log.split(/\r?\n/).map(s=>s.match(/\[Server\] (SOIL_(?:TAG|ITEM|NATIVE)_\w+)$/)?.[1]).filter(Boolean);
    const keys=key=>['gear','brick','caps','block','feather','ordinary','attached','chest','sealed'].map(s=>'SOIL_NATIVE_'+key+'_'+s);
    // A reload can complete while several identical polling commands are queued.
    assert.deepEqual(tokens.filter((s,i)=>!['SOIL_TAG_AFTER','SOIL_NATIVE_PLACE'].includes(s)||tokens[i-1]!==s),[
        ...(returning?keys('RESTORED'):[]),'SOIL_TAG_BEFORE','SOIL_TAG_AFTER','SOIL_NATIVE_READY','SOIL_ITEM_SETUP',
        ...keys('SET'),'SOIL_ITEM_OK',...keys('OK'),'SOIL_NATIVE_PLACE']);
    assert.deepEqual(nativeItems,[
        {Slot:7,id:'minecraft:brick',Count:6,ForgeCaps:{'soilcheck:probe':{value:913}}},
        {Slot:8,id:'soilcheck:gear',Count:7,tag:{probe:42}},
        {Slot:6,id:'minecraft:feather',Count:4,types:['NaN','-Infinity']}
    ]);
    const [brick,gear]=nativeItems;
    return {before,after,restored:returning,nativeBlock:'soilcheck:probe_block',gear:gear.Count,probe:gear.tag.probe,
        bricks:brick.Count,capability:brick.ForgeCaps['soilcheck:probe'].value,
        nestedGear:9,nonFinite:true,sealedLoot:true,forgePlacement:'minecraft:granite'};
}
